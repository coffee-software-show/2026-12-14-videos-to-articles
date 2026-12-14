package com.coffeesoftware.vta;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Thin wrapper around the {@code yt-dlp} and {@code ffmpeg} command line tools.
 */
@Component
class YouTube {

    record Entry(String id, String title, String url, Integer durationSeconds) {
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
     * Lists every video on the channel (the uploads tab), newest first, without downloading anything.
     */
    List<Entry> list() throws Exception {
        var command = base();
        command.addAll(List.of("--flat-playlist", "--dump-single-json"));
        if (properties.maxVideos() > 0)
            command.addAll(List.of("--playlist-end", Integer.toString(properties.maxVideos())));
        command.add(properties.channelUrl());
        var output = run(command, 10);
        var root = json.readTree(output);
        var entries = new ArrayList<Entry>();
        collect(root, entries);
        return entries;
    }

    private void collect(JsonNode node, List<Entry> entries) {
        var children = node.get("entries");
        if (children == null) {
            var id = node.path("id").asString(null);
            if (id != null && node.path("ie_key").asString("Youtube").equals("Youtube")) {
                var duration = node.path("duration");
                entries.add(new Entry(id, node.path("title").asString(id), "https://www.youtube.com/watch?v=" + id,
                        duration.isNumber() ? duration.asInt() : null));
            }
            return;
        }
        for (var child : children)
            collect(child, entries);
    }

    /**
     * Downloads the best audio track for a video and converts it to 16 kHz mono WAV, which is what Whisper
     * wants. Returns the path to the WAV file.
     */
    Path downloadAudio(String videoId) throws Exception {
        var dir = properties.audioDirectory();
        Files.createDirectories(dir);
        var wav = dir.resolve(videoId + ".wav");
        if (Files.exists(wav) && Files.size(wav) > 0)
            return wav;

        diskGuard.check();
        var command = base();
        command.addAll(List.of("-f", "bestaudio", "--no-playlist", "--no-part", "-o",
                dir.resolve(videoId + ".%(ext)s").toString(), "--print", "after_move:filepath",
                "https://www.youtube.com/watch?v=" + videoId));
        var downloaded = Path.of(run(command, 60).strip().lines().reduce((a, b) -> b).orElseThrow());

        var tmp = dir.resolve(videoId + ".wav.tmp");
        try {
            diskGuard.check();
        }
        catch (DiskGuard.DiskSpaceException e) {
            Files.deleteIfExists(downloaded);
            throw e;
        }
        run(List.of(properties.ffmpeg(), "-nostdin", "-y", "-loglevel", "error", "-i", downloaded.toString(), "-ar",
                "16000", "-ac", "1", "-c:a", "pcm_s16le", "-f", "wav", tmp.toString()), 30);
        Files.move(tmp, wav);
        Files.deleteIfExists(downloaded);
        log.info("downloaded audio for {} to {}", videoId, wav);
        return wav;
    }

    private List<String> base() {
        var command = new ArrayList<>(List.of(properties.ytDlp(), "--no-update", "--no-warnings", "--ignore-config"));
        var cookies = properties.cookiesFile();
        if (cookies != null && Files.isReadable(cookies))
            command.addAll(List.of("--cookies", cookies.toString()));
        return command;
    }

    private static String run(List<String> command, int timeoutMinutes) throws IOException, InterruptedException {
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
            if (process.exitValue() != 0)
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
