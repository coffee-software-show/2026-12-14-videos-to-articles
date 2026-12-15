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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Thin wrapper around the {@code yt-dlp} and {@code ffmpeg} command line tools.
 */
@Component
class YouTube {

    record Entry(String id, String title, String url, Integer durationSeconds, LocalDate uploadDate,
                 String description) {
    }

    private static final Logger log = LoggerFactory.getLogger(YouTube.class);

    private final VtaProperties properties;

    private final ObjectMapper json;

    private final DiskGuard diskGuard;

    YouTube(VtaProperties properties, ObjectMapper json, DiskGuard diskGuard) {
        this.properties = properties;
        this.json = json;
        this.diskGuard = diskGuard;
    }

    /**
     * Lists every video on the channel (the uploads tab), newest first, with its upload date and description,
     * without downloading any media.
     */
    List<Entry> list() throws Exception {
        var command = base();
        command.addAll(List.of("--skip-download", "--ignore-errors", "--print",
                "%(.{id,title,duration,upload_date,description})j"));
        if (properties.maxVideos() > 0)
            command.addAll(List.of("--playlist-end", Integer.toString(properties.maxVideos())));
        command.add(properties.channelUrl());
        var entries = new ArrayList<Entry>();
        for (var line : run(command, 30, true).lines().toList()) {
            if (!line.startsWith("{"))
                continue;
            var node = json.readTree(line);
            var id = node.path("id").asString(null);
            if (id == null)
                continue;
            var duration = node.path("duration");
            var uploaded = node.path("upload_date").asString(null);
            entries.add(new Entry(id, node.path("title").asString(id), "https://www.youtube.com/watch?v=" + id,
                    duration.isNumber() ? duration.asInt() : null,
                    uploaded == null ? null : LocalDate.parse(uploaded, DateTimeFormatter.BASIC_ISO_DATE),
                    node.path("description").asString("")));
        }
        return entries;
    }

    /** YouTube refused us with its "Sign in to confirm you're not a bot" check. */
    static final class BlockedException extends RuntimeException {

        BlockedException(String message) {
            super(message);
        }

    }

    record Download(Path video, Path wav) {
    }

    /**
     * Downloads the full video (best quality, merged to mp4) and keeps it, then extracts a 16 kHz mono WAV from it,
     * which is what Whisper wants. Nothing is ever deleted; existing files are reused.
     */
    Download download(String videoId) throws Exception {
        var videosDir = properties.videosDirectory();
        var audioDir = properties.audioDirectory();
        Files.createDirectories(videosDir);
        Files.createDirectories(audioDir);

        var video = existingVideo(videosDir, videoId);
        if (video == null) {
            diskGuard.check();
            var command = base();
            command.addAll(List.of("-f", "bv*+ba/b", "--merge-output-format", "mp4", "--no-playlist", "-o",
                    videosDir.resolve(videoId + ".%(ext)s").toString(), "--print", "after_move:filepath",
                    "https://www.youtube.com/watch?v=" + videoId));
            video = Path.of(run(command, 120).strip().lines().reduce((a, b) -> b).orElseThrow());
            log.info("downloaded video {} to {} ({} MB)", videoId, video, Files.size(video) / (1024 * 1024));
        }

        var wav = audioDir.resolve(videoId + ".wav");
        if (!(Files.exists(wav) && Files.size(wav) > 0)) {
            diskGuard.check();
            var tmp = audioDir.resolve(videoId + ".wav.tmp");
            run(List.of(properties.ffmpeg(), "-nostdin", "-y", "-loglevel", "error", "-i", video.toString(), "-vn",
                    "-ar", "16000", "-ac", "1", "-c:a", "pcm_s16le", "-f", "wav", tmp.toString()), 30);
            Files.move(tmp, wav);
        }
        return new Download(video, wav);
    }

    private static Path existingVideo(Path dir, String videoId) throws IOException {
        try (var files = Files.list(dir)) {
            var finished = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(videoId) + "\\.(mp4|mkv|webm)");
            return files.filter(f -> finished.matcher(f.getFileName().toString()).matches()).findFirst().orElse(null);
        }
    }

    private List<String> base() {
        var command = new ArrayList<>(List.of(properties.ytDlp(), "--no-update", "--no-warnings", "--ignore-config"));
        // YouTube requires solving a JavaScript challenge before it lists formats; yt-dlp needs a JS runtime for it
        if (properties.jsRuntime() != null && !properties.jsRuntime().isBlank())
            command.addAll(List.of("--js-runtimes", properties.jsRuntime()));
        var cookies = properties.cookiesFile();
        if (cookies != null && Files.isReadable(cookies))
            command.addAll(List.of("--cookies", cookies.toString()));
        return command;
    }

    private static String run(List<String> command, int timeoutMinutes) throws IOException, InterruptedException {
        return run(command, timeoutMinutes, false);
    }

    private static String run(List<String> command, int timeoutMinutes, boolean tolerateFailure)
            throws IOException, InterruptedException {
        var stdout = Files.createTempFile("vta", ".out");
        var stderr = Files.createTempFile("vta", ".err");
        try {
            var process = new ProcessBuilder(command).redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile())
                .start();
            if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new IOException("timed out after " + timeoutMinutes + "m: " + command);
            }
            if (process.exitValue() != 0 && !(tolerateFailure && Files.size(stdout) > 0)) {
                var error = Files.readString(stderr, StandardCharsets.UTF_8).strip();
                if (error.contains("confirm you") && error.contains("not a bot"))
                    throw new BlockedException(error);
            }
            if (process.exitValue() != 0 && !(tolerateFailure && Files.size(stdout) > 0))
                throw new IOException("exit " + process.exitValue() + " from " + command.getFirst() + ": "
                        + Files.readString(stderr, StandardCharsets.UTF_8).strip());
            return Files.readString(stdout, StandardCharsets.UTF_8);
        }
        finally {
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
        }
    }

}
