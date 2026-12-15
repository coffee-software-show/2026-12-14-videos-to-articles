package com.coffeesoftware.vta;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * Settings for the videos-to-articles pipeline.
 *
 * @param channelUrl           the YouTube channel (or playlist) whose videos we process
 * @param dataDirectory        where audio files and finished articles are written
 * @param ytDlp                the yt-dlp executable
 * @param ffmpeg               the ffmpeg executable, used to make 16 kHz mono WAV for Whisper
 * @param cookiesFile          optional Netscape cookies file passed to yt-dlp, for when YouTube demands sign-in
 * @param maxVideos            cap on how many videos discovery records (0 means all)
 * @param worthyScore          minimum evaluation score (0-100) for a transcript to become an article
 * @param downloadConcurrency  how many videos to download at the same time
 * @param minFreeDiskGb        if the data directory's disk has less than this many GB free, the job stops
 * @param maxAttempts          give up on a video after this many failures in any one stage
 * @param minDurationSeconds   skip anything shorter than this (Shorts and teasers); only long-form videos
 * @param githubOrg            the GitHub organization holding the code for the videos
 * @param repositoryWindowDays a repository is a candidate for a video if dated within this many days of the upload
 * @param codeBudgetChars      how much of a repository's source to hand the LLM when writing
 * @param jsRuntime            the JavaScript runtime yt-dlp uses for YouTube's challenges (deno, node, bun...)
 */
@ConfigurationProperties(prefix = "vta")
record VtaProperties(String channelUrl, Path dataDirectory, String ytDlp, String ffmpeg, Path cookiesFile,
                     int maxVideos, int worthyScore, int downloadConcurrency, long minFreeDiskGb, int maxAttempts,
                     int minDurationSeconds, String githubOrg, int repositoryWindowDays, int codeBudgetChars,
                     String jsRuntime) {

    Path audioDirectory() {
        return dataDirectory.resolve("audio");
    }

    Path videosDirectory() {
        return dataDirectory.resolve("videos");
    }

    Path finishedAudioDirectory() {
        return audioDirectory().resolve("finished");
    }

    Path repositoriesDirectory() {
        return dataDirectory.resolve("repositories");
    }

    Path articlesDirectory() {
        return dataDirectory.resolve("articles");
    }
}
