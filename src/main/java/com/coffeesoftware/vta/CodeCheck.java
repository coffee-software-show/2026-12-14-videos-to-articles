package com.coffeesoftware.vta;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Checks that the code blocks in an article really come from the repository's source, rather than being
 * plausible-looking code the model made up. A block passes when enough of its meaningful lines appear verbatim
 * (ignoring indentation and whitespace) in the source.
 */
final class CodeCheck {

    record Block(String language, String code, int start, int end) {
    }

    static final double THRESHOLD = 0.8;

    /**
     * Commands typed and output shown during the demo (a curl, a JSON response, a GraphQL query) legitimately
     * aren't in the repository, so only source and configuration blocks are checked.
     */
    private static final java.util.Set<String> NOT_SOURCE = java.util.Set.of("", "bash", "sh", "shell", "zsh",
            "console", "terminal", "text", "txt", "plaintext", "output", "http", "json", "graphql", "gql");

    private static final Pattern FENCE = Pattern.compile("(?m)^```([^\\n`]*)\\n(.*?)^```[ \\t]*$", Pattern.DOTALL);

    private CodeCheck() {
    }

    static List<Block> blocks(String markdown) {
        var blocks = new ArrayList<Block>();
        var matcher = FENCE.matcher(markdown);
        while (matcher.find())
            blocks.add(new Block(matcher.group(1).strip(), matcher.group(2), matcher.start(), matcher.end()));
        return blocks;
    }

    /** The blocks in the article that are not (mostly) found in the source. */
    static List<Block> unverified(String markdown, String source) {
        var haystack = normalize(source);
        return blocks(markdown).stream()
            .filter(b -> !NOT_SOURCE.contains(b.language().toLowerCase()))
            .filter(b -> coverage(b.code(), haystack) < THRESHOLD)
            .toList();
    }

    /** The article with the given blocks cut out. */
    static String without(String markdown, List<Block> blocks) {
        var result = new StringBuilder(markdown);
        blocks.stream()
            .sorted((a, b) -> Integer.compare(b.start(), a.start()))
            .forEach(b -> result.delete(b.start(), Math.min(result.length(), b.end())));
        return result.toString().replaceAll("\\n{3,}", "\n\n");
    }

    /** Fraction of the block's meaningful lines that appear in the (normalized) source. */
    static double coverage(String code, String normalizedSource) {
        int considered = 0, found = 0;
        for (var line : code.split("\\R")) {
            var stripped = line.strip();
            if (!meaningful(stripped))
                continue;
            var normalized = normalize(stripped);
            if (normalized.length() < 4)
                continue;
            considered++;
            if (normalizedSource.contains(normalized))
                found++;
        }
        return considered == 0 ? 1.0 : (double) found / considered;
    }

    private static boolean meaningful(String line) {
        if (line.isEmpty() || line.startsWith("import ") || line.startsWith("package ") || line.startsWith("//")
                || line.startsWith("#") || line.startsWith("<!--") || line.startsWith("*") || line.startsWith("/*"))
            return false;
        if (line.matches("[{}()\\[\\];,.<>/\\s]*"))
            return false; // braces, closing tags and other punctuation-only lines
        return !line.contains("...") && !line.contains("…");
    }

    /** Drop all whitespace, so indentation and line wrapping don't matter. */
    private static String normalize(String text) {
        return text.replaceAll("\\s+", "");
    }

}
