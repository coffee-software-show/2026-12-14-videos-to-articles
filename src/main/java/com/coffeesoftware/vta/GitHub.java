package com.coffeesoftware.vta;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Finds and fetches the companion code for a video from the GitHub organization (via the {@code gh} CLI, which
 * keeps working when the Mac's keychain is locked).
 */
@Component
class GitHub {

    record Repository(String name, String description, LocalDate created) {

        String url(String org) {
            return "https://github.com/" + org + "/" + name;
        }

    }

    private static final Logger log = LoggerFactory.getLogger(GitHub.class);

    private static final Pattern NAME_DATE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})-");

    private static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", "target", "build", "node_modules", ".mvn",
            ".idea", ".gradle", ".vscode", "dist", "out", ".next");

    private static final Set<String> CODE_EXTENSIONS = Set.of("java", "kt", "kts", "groovy", "gradle", "xml",
            "properties", "yml", "yaml", "sql", "md", "json", "toml", "html", "ts", "tsx", "js", "py", "go", "rs",
            "swift", "proto", "graphql", "gql", "sh", "dockerfile", "conf");

    private final VtaProperties properties;

    private final ObjectMapper json;

    private final DiskGuard diskGuard;

    private final AtomicReference<List<Repository>> repositories = new AtomicReference<>();

    GitHub(VtaProperties properties, ObjectMapper json, DiskGuard diskGuard) {
        this.properties = properties;
        this.json = json;
        this.diskGuard = diskGuard;
    }

    /**
     * A repository is usually just a name in {@code vta.github-org}, but can also be a full {@code owner/name} for
     * code that lives elsewhere (set by hand in the {@code video.repository} column).
     */
    String url(String repository) {
        return "https://github.com/" + (repository.contains("/") ? repository : properties.githubOrg() + "/" + repository);
    }

    /** Every repository in the organization; fetched once per run. */
    List<Repository> repositories() throws Exception {
        var cached = repositories.get();
        if (cached != null)
            return cached;
        var output = run(List.of("gh", "repo", "list", properties.githubOrg(), "--limit", "1000", "--json",
                "name,description,createdAt"), 5, null);
        var list = new ArrayList<Repository>();
        for (var node : json.readTree(output)) {
            var name = node.path("name").asString();
            list.add(new Repository(name, node.path("description").asString(""), dateOf(name,
                    LocalDate.parse(node.path("createdAt").asString().substring(0, 10)))));
        }
        repositories.set(List.copyOf(list));
        return repositories.get();
    }

    /** Repositories whose date (from the name, else creation) is within the window around the upload date. */
    List<Repository> candidates(LocalDate uploaded) throws Exception {
        var days = properties.repositoryWindowDays();
        return repositories().stream()
            .filter(r -> !r.created().isBefore(uploaded.minusDays(days)) && !r.created().isAfter(uploaded.plusDays(days)))
            .sorted(Comparator.comparing(Repository::created))
            .toList();
    }

    /** A repository in our organization explicitly linked from the video's description, if any. */
    String linkedRepository(String description) throws Exception {
        if (description == null)
            return null;
        var matcher = Pattern
            .compile("github\\.com/" + Pattern.quote(properties.githubOrg()) + "/([A-Za-z0-9._-]+)",
                    Pattern.CASE_INSENSITIVE)
            .matcher(description);
        var names = repositories().stream().map(Repository::name).toList();
        while (matcher.find()) {
            var name = matcher.group(1).replaceAll("\\.git$", "");
            for (var known : names)
                if (known.equalsIgnoreCase(name))
                    return known;
        }
        return null;
    }

    /**
     * The repository's source, as one text bundle for the LLM: build files and READMEs first, then main sources,
     * then the rest, until the character budget is used up. Clones (shallow) on first use and never deletes.
     */
    String sourceBundle(String name) throws Exception {
        var dir = properties.repositoriesDirectory().resolve(name.replace('/', '_'));
        if (!Files.isDirectory(dir.resolve(".git"))) {
            diskGuard.check();
            Files.createDirectories(properties.repositoriesDirectory());
            // https with gh as the credential helper: unlike ssh (agent) or the osxkeychain helper, this keeps
            // working while the Mac's screen is locked
            run(List.of("git", "-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential", "clone",
                    "--depth", "1", url(name) + ".git", dir.toString()), 10, null);
            log.info("cloned {} to {}", name, dir);
        }
        var files = new ArrayList<Path>();
        Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path d, java.nio.file.attribute.BasicFileAttributes a) {
                return !d.equals(dir) && SKIPPED_DIRECTORIES.contains(d.getFileName().toString())
                        ? java.nio.file.FileVisitResult.SKIP_SUBTREE : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                if (isCode(f) && a.size() < 40_000)
                    files.add(f);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        files.sort(Comparator.comparingInt((Path f) -> priority(dir.relativize(f).toString()))
            .thenComparing(f -> dir.relativize(f).toString()));

        var budget = properties.codeBudgetChars();
        var bundle = new StringBuilder();
        var omitted = new ArrayList<String>();
        for (var f : files) {
            var relative = dir.relativize(f).toString();
            String content;
            try {
                content = Files.readString(f, StandardCharsets.UTF_8);
            }
            catch (java.nio.charset.MalformedInputException e) {
                continue;
            }
            var section = "===== FILE: " + relative + " =====\n" + content.strip() + "\n\n";
            if (bundle.length() + section.length() > budget) {
                omitted.add(relative);
                continue;
            }
            bundle.append(section);
        }
        if (!omitted.isEmpty())
            bundle.append("(").append(omitted.size()).append(" more files omitted for length: ")
                .append(String.join(", ", omitted.subList(0, Math.min(40, omitted.size()))))
                .append(")\n");
        return bundle.toString();
    }

    private static boolean isCode(Path f) {
        var name = f.getFileName().toString().toLowerCase();
        if (name.startsWith("mvnw") || name.startsWith("gradlew") || name.equals("package-lock.json")
                || name.endsWith(".min.js"))
            return false;
        if (name.equals("dockerfile") || name.equals("makefile"))
            return true;
        var dot = name.lastIndexOf('.');
        return dot > 0 && CODE_EXTENSIONS.contains(name.substring(dot + 1));
    }

    private static int priority(String path) {
        var lower = path.toLowerCase();
        if (lower.endsWith("readme.md"))
            return 0;
        if (lower.endsWith("pom.xml") || lower.endsWith("build.gradle") || lower.endsWith("build.gradle.kts")
                || lower.endsWith("package.json") || lower.endsWith("compose.yaml") || lower.endsWith("compose.yml"))
            return 1;
        if (lower.contains("src/main/"))
            return 2;
        if (lower.endsWith(".md"))
            return 4;
        if (lower.contains("src/test/"))
            return 5;
        return 3;
    }

    private static LocalDate dateOf(String name, LocalDate created) {
        var matcher = NAME_DATE.matcher(name);
        if (matcher.find()) {
            try {
                return LocalDate.parse(matcher.group(1));
            }
            catch (java.time.format.DateTimeParseException ignored) {
                // not really a date
            }
        }
        return created;
    }

    private static String run(List<String> command, int timeoutMinutes, Path cwd)
            throws IOException, InterruptedException {
        var out = Files.createTempFile("gh", ".out");
        var err = Files.createTempFile("gh", ".err");
        try {
            var builder = new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(err.toFile());
            if (cwd != null)
                builder.directory(cwd.toFile());
            var process = builder.start();
            if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new IOException("timed out after " + timeoutMinutes + "m: " + command);
            }
            if (process.exitValue() != 0)
                throw new IOException("exit " + process.exitValue() + " from " + command + ": "
                        + Files.readString(err).strip());
            return Files.readString(out);
        }
        finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

}
