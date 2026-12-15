package com.coffeesoftware.vta;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.audio.transcription.TranscriptionModel;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.RunIdIncrementer;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

/**
 * The videos-to-articles job:
 * <ol>
 * <li>{@code discover} lists every video on the channel and records it in PostgreSQL</li>
 * <li>{@code download} fetches each long-form video, several at a time, keeps it, and extracts a 16 kHz WAV</li>
 * <li>{@code transcribe} sends each WAV to Whisper (via Spring AI), stores the transcript, and moves the WAV to
 * {@code audio/finished}</li>
 * <li>{@code matchCode} finds the GitHub repository with each video's code, if it has one</li>
 * <li>{@code evaluate} asks an LLM whether the transcript would make a good article</li>
 * <li>{@code write} has the LLM write an article for every transcript that made the cut, quoting the real code
 * from the matched repository</li>
 * </ol>
 * Every step works from what is pending in the database, so the job is safe to rerun at any time.
 */
@Configuration
class Pipeline {

    private static final Logger log = LoggerFactory.getLogger(Pipeline.class);

    @Bean
    Job videosToArticlesJob(JobRepository repository, Step discover, Step matchCode, Step download, Step transcribe,
            Step evaluate, Step write) {
        return new JobBuilder("videosToArticles", repository).incrementer(new RunIdIncrementer())
            .start(discover)
            .next(download)
            .next(transcribe)
            .next(matchCode)
            .next(evaluate)
            .next(write)
            .build();
    }

    @Bean
    Step discover(JobRepository repository, PlatformTransactionManager tx, YouTube youTube, Videos videos,
            DiskGuard diskGuard, VtaProperties properties) {
        return new StepBuilder("discover", repository).tasklet((contribution, context) -> {
            diskGuard.check();
            var entries = youTube.list();
            var longForm = entries.stream()
                .filter(e -> e.durationSeconds() == null || e.durationSeconds() >= properties.minDurationSeconds())
                .toList();
            longForm.forEach(videos::upsert);
            log.info("discovered {} long-form videos (skipped {} shorter than {}s)", longForm.size(),
                    entries.size() - longForm.size(), properties.minDurationSeconds());
            return RepeatStatus.FINISHED;
        }, tx).build();
    }

    // match code

    record Matched(String id, String repository, String reason) {
    }

    @Bean
    @StepScope
    ItemReader<String> matchReader(Videos videos) {
        return queue(videos::needingCodeMatch);
    }

    @Bean
    Step matchCode(JobRepository repository, PlatformTransactionManager tx, ItemReader<String> matchReader,
            GitHub gitHub, Editor editor, Videos videos) {
        ItemProcessor<String, Matched> processor = guarded(videos, id -> {
            var video = videos.get(id);
            var linked = gitHub.linkedRepository(video.description());
            if (linked != null)
                return log(new Matched(id, linked, "linked from the video description"), video);
            var candidates = gitHub.candidates(video.uploadDate());
            if (candidates.isEmpty())
                return log(new Matched(id, null, "no repositories dated near the upload"), video);
            var listing = new StringBuilder();
            for (var c : candidates)
                listing.append(c.created()).append(" | ").append(c.name()).append(" | ").append(c.description())
                    .append('\n');
            var description = video.description() == null ? "" : video.description();
            var transcript = video.transcript();
            var answer = editor.match(video.title(), video.uploadDate().toString(),
                    description.length() > 1500 ? description.substring(0, 1500) : description,
                    sample(transcript), listing.toString());
            var chosen = candidates.stream()
                .map(GitHub.Repository::name)
                .filter(n -> n.equalsIgnoreCase(answer.repository() == null ? "" : answer.repository().strip()))
                .findFirst()
                .orElse(null);
            return log(new Matched(id, chosen, answer.reason()), video);
        });
        ItemWriter<Matched> writer = chunk -> chunk.forEach(m -> videos.matched(m.id(), m.repository(), m.reason()));
        return new StepBuilder("matchCode", repository).<String, Matched>chunk(1)
            .reader(matchReader)
            .processor(processor)
            .writer(writer)
            .transactionManager(tx)
            .build();
    }

    private static Matched log(Matched matched, Videos.Video video) {
        log.info("code for {} \"{}\": {} ({})", video.id(), video.title(),
                matched.repository() == null ? "none" : matched.repository(), matched.reason());
        return matched;
    }

    // download

    record Downloaded(String id, YouTube.Download files) {
    }

    @Bean
    @StepScope
    ItemReader<String> downloadReader(Videos videos) {
        return queue(videos::needingDownload);
    }

    @Bean
    Step download(JobRepository repository, PlatformTransactionManager tx, ItemReader<String> downloadReader,
            YouTube youTube, Videos videos, VtaProperties properties) {
        // in Spring Batch 6 the step's task executor processes the items of a chunk concurrently, so the
        // chunk size is the number of videos we download at once
        var concurrency = Math.max(1, properties.downloadConcurrency());
        var executor = new SimpleAsyncTaskExecutor("download-");
        executor.setConcurrencyLimit(concurrency);
        // once YouTube says "confirm you're not a bot", stop asking it for anything else this run: the remaining
        // videos stay pending (without burning an attempt) and get picked up by a later run
        var blocked = new java.util.concurrent.atomic.AtomicBoolean();
        ItemProcessor<String, Downloaded> download = guarded(videos, id -> new Downloaded(id, youTube.download(id)));
        ItemProcessor<String, Downloaded> processor = id -> {
            if (blocked.get())
                return null;
            try {
                return download.process(id);
            }
            catch (YouTube.BlockedException e) {
                if (blocked.compareAndSet(false, true))
                    log.warn("YouTube is asking us to prove we're not a bot; skipping the remaining downloads this "
                            + "run. Provide signed-in cookies via vta.cookies-file, or wait and rerun later.");
                return null;
            }
        };
        ItemWriter<Downloaded> writer = chunk -> chunk
            .forEach(d -> videos.downloaded(d.id(), d.files().video().toString(), d.files().wav().toString()));
        return new StepBuilder("download", repository).<String, Downloaded>chunk(concurrency)
            .reader(downloadReader)
            .processor(processor)
            .writer(writer)
            .transactionManager(tx)
            .taskExecutor(executor)
            .build();
    }

    // transcribe

    record Transcribed(String id, Path wav, String transcript) {
    }

    @Bean
    @StepScope
    ItemReader<String> transcribeReader(Videos videos) {
        return queue(videos::needingTranscription);
    }

    @Bean
    Step transcribe(JobRepository repository, PlatformTransactionManager tx, ItemReader<String> transcribeReader,
            TranscriptionModel whisper, Videos videos, DiskGuard diskGuard, VtaProperties properties) {
        ItemProcessor<String, Transcribed> processor = guarded(videos, id -> {
            diskGuard.check();
            var video = videos.get(id);
            var wav = Path.of(video.audioPath());
            var started = Instant.now();
            var text = whisper.transcribe(new FileSystemResource(wav));
            if (text == null || text.isBlank())
                throw new IllegalStateException("whisper returned an empty transcript");
            log.info("transcribed {} ({} chars) in {}s", id, text.length(),
                    Instant.now().getEpochSecond() - started.getEpochSecond());
            return new Transcribed(id, wav, text.strip());
        });
        ItemWriter<Transcribed> writer = chunk -> {
            var finished = properties.finishedAudioDirectory();
            Files.createDirectories(finished);
            for (var t : chunk) {
                var moved = t.wav().getParent().equals(finished) ? t.wav()
                        : Files.move(t.wav(), finished.resolve(t.wav().getFileName()), StandardCopyOption.REPLACE_EXISTING);
                videos.transcribed(t.id(), t.transcript(), moved.toString());
            }
        };
        return new StepBuilder("transcribe", repository).<String, Transcribed>chunk(1)
            .reader(transcribeReader)
            .processor(processor)
            .writer(writer)
            .transactionManager(tx)
            .build();
    }

    // evaluate

    record Evaluated(String id, Editor.Evaluation evaluation) {
    }

    @Bean
    @StepScope
    ItemReader<String> evaluateReader(Videos videos) {
        return queue(videos::needingEvaluation);
    }

    @Bean
    Step evaluate(JobRepository repository, PlatformTransactionManager tx, ItemReader<String> evaluateReader,
            Editor editor, Videos videos, VtaProperties properties) {
        ItemProcessor<String, Evaluated> processor = guarded(videos, id -> {
            var video = videos.get(id);
            var evaluation = editor.evaluate(video.title(), video.transcript());
            log.info("evaluated {} \"{}\": {}/100", id, video.title(), evaluation.score());
            return new Evaluated(id, evaluation);
        });
        ItemWriter<Evaluated> writer = chunk -> chunk.forEach(e -> videos.evaluated(e.id(), e.evaluation().score(),
                e.evaluation().score() >= properties.worthyScore(), e.evaluation().reasoning()));
        return new StepBuilder("evaluate", repository).<String, Evaluated>chunk(1)
            .reader(evaluateReader)
            .processor(processor)
            .writer(writer)
            .transactionManager(tx)
            .build();
    }

    // write

    record Written(String id, Editor.Article article, Path path) {
    }

    @Bean
    @StepScope
    ItemReader<String> writeReader(Videos videos) {
        return queue(videos::needingArticle);
    }

    @Bean
    Step write(JobRepository repository, PlatformTransactionManager tx, ItemReader<String> writeReader, Editor editor,
            Videos videos, VtaProperties properties, DiskGuard diskGuard, GitHub gitHub) {
        ItemProcessor<String, Written> processor = guarded(videos, id -> {
            diskGuard.check();
            var video = videos.get(id);
            var repositoryUrl = video.repository() == null ? null : gitHub.url(video.repository());
            var source = video.repository() == null ? null : gitHub.sourceBundle(video.repository());
            var article = editor.write(video.title(), video.url(), video.transcript(), repositoryUrl, source);
            var dir = properties.articlesDirectory();
            Files.createDirectories(dir);
            var path = dir.resolve(id + "-" + slug(article.title()) + ".md");
            Files.writeString(path, frontMatter(video, article, repositoryUrl) + article.markdown().strip() + "\n");
            log.info("wrote article for {}: {}", id, path);
            return new Written(id, article, path);
        });
        ItemWriter<Written> writer = chunk -> chunk.forEach(
                w -> videos.written(w.id(), w.article().title(), w.article().markdown(), w.path().toString()));
        return new StepBuilder("write", repository).<String, Written>chunk(1)
            .reader(writeReader)
            .processor(processor)
            .writer(writer)
            .transactionManager(tx)
            .build();
    }

    // plumbing

    interface Work<O> {

        O apply(String id) throws Exception;

    }

    /**
     * Runs one video through a stage. An ordinary failure (a video YouTube won't serve, a model hiccup) is recorded
     * against that video and the stage moves on; it gets retried on the next run until it hits
     * {@code vta.max-attempts}. Running low on disk is never swallowed: it fails the step and stops the job.
     */
    private static <O> ItemProcessor<String, O> guarded(Videos videos, Work<O> work) {
        return id -> {
            try {
                return work.apply(id);
            }
            catch (DiskGuard.DiskSpaceException | YouTube.BlockedException e) {
                throw e;
            }
            catch (Exception e) {
                log.warn("failed on video {}: {}", id, e.toString());
                videos.failed(id, e);
                return null;
            }
        };
    }

    /** A thread-safe reader over the ids that are pending when the step starts. */
    private static ItemReader<String> queue(Supplier<List<String>> ids) {
        var queue = new ConcurrentLinkedQueue<>(ids.get());
        return queue::poll;
    }

    /** The start, middle and end of a long transcript, so a slow intro doesn't hide the demo. */
    static String sample(String transcript) {
        var slice = 3000;
        if (transcript.length() <= slice * 3)
            return transcript;
        var middle = transcript.length() / 2 - slice / 2;
        return transcript.substring(0, slice) + "\n[...]\n" + transcript.substring(middle, middle + slice)
                + "\n[...]\n" + transcript.substring(transcript.length() - slice);
    }

    private static String slug(String title) {
        var slug = title.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return slug.length() > 80 ? slug.substring(0, 80) : slug;
    }

    private static String frontMatter(Videos.Video video, Editor.Article article, String repositoryUrl) {
        return """
                ---
                title: "%s"
                video: %s
                video_title: "%s"
                date: %s
                code: %s
                code_blocks_removed: %d
                ---

                """.formatted(article.title().replace("\"", "\\\""), video.url(),
                video.title().replace("\"", "\\\""), video.uploadDate(), repositoryUrl == null ? "" : repositoryUrl,
                article.removedCodeBlocks());
    }

}
