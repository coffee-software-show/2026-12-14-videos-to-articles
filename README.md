# Videos to Articles

A Spring Batch application that turns the videos on [youtube.com/@coffeesoftware](https://www.youtube.com/@coffeesoftware) into blog articles.
Everything runs locally: no API keys, no cloud bills.

## The pipeline

The `videosToArticles` job has five steps.
Each step works from what is still pending in PostgreSQL, so you can stop the job at any time and rerun it; it picks up where it left off.

1. **discover** - lists every video on the channel with `yt-dlp` and records it in the `video` table.
2. **download** - downloads each video's audio track, several at once (`vta.download-concurrency`), and converts it to 16 kHz mono WAV with `ffmpeg`.
3. **transcribe** - sends each WAV to Whisper through Spring AI's `TranscriptionModel`, stores the transcript, and deletes the WAV.
4. **evaluate** - asks an LLM (Spring AI `ChatClient` on Ollama) to score the transcript from 0 to 100 as article material.
5. **write** - for every video scoring at least `vta.worthy-score`, the LLM writes a Markdown article into `articles/` under the data directory.

A failure on one video (YouTube refuses it, a model hiccup) is recorded in `video.last_error` and the job moves on.
The video is retried on later runs until it has failed `vta.max-attempts` times.

### Disk safety

Before every download, conversion, transcription and article write, the job checks free disk space.
If the disk holding `vta.data-directory` has less than `vta.min-free-disk-gb` (default 100 GB) free, the job fails immediately rather than continuing.

## The models

* **Whisper**: [whisper.cpp](https://github.com/ggml-org/whisper.cpp) with the `large-v3-turbo` model, running natively so it gets the Apple Silicon GPU.
  Its server speaks the OpenAI transcription API, so the app uses the stock Spring AI OpenAI transcription client pointed at `localhost`.
* **LLM**: [Ollama](https://ollama.com), also native for GPU access.
  The default model is `gpt-oss:120b` (65 GB; it fits comfortably in 128 GB of unified memory); set `spring.ai.ollama.chat.model` to use another one, for example `qwen3:32b` on smaller machines.

Swapping in hosted OpenAI Whisper is a matter of setting `spring.ai.openai.api-key` and removing `spring.ai.openai.audio.transcription.base-url`.

## Where the data goes

Everything the pipeline writes lives under one root folder, `vta.data-directory`:
`videos/` (full MP4s), `audio/` and `audio/finished/` (16 kHz WAVs), `articles/` (Markdown), `repositories/` (cloned code).
It defaults to `~/Drive/developer-advocacy/videos-to-articles-data` (a Synology Drive folder that syncs to the NAS).
Set it with the `VTA_DATA_DIRECTORY` environment variable or `--vta.data-directory=/some/path`.
Transcripts, scores and article text are also kept in PostgreSQL; back them up with
`docker compose exec -T postgres pg_dump -U vta vta > "$VTA_DATA_DIRECTORY/vta.sql"`.

## Running it

Prerequisites: Java 25, Docker, `yt-dlp`, `ffmpeg`, Node (yt-dlp uses it to solve YouTube's JavaScript challenges; set `vta.js-runtime` for Deno or Bun), `whisper.cpp` (`brew install whisper-cpp`) and Ollama.

```shell
# 1. the Whisper model (1.6 GB)
mkdir -p ~/.whisper-models
curl -L -o ~/.whisper-models/ggml-large-v3-turbo.bin \
  https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo.bin

# 2. the Whisper server, on an OpenAI-compatible path
whisper-server -m ~/.whisper-models/ggml-large-v3-turbo.bin --port 8178 \
  --inference-path /v1/audio/transcriptions -t 8

# 3. the LLM
ollama pull gpt-oss:120b

# 4. the job (PostgreSQL is started from compose.yaml automatically)
./mvnw spring-boot:run
```

Useful override: `--vta.max-videos=2` for a quick trial.

YouTube will eventually demand sign-in ("confirm you're not a bot").
Export your signed-in youtube.com cookies in Netscape format (for example with the "Get cookies.txt LOCALLY" Chrome extension) to `~/.yt-secrets/cookies.txt`, or point `vta.cookies-file` elsewhere.
When blocked, the download step stops asking YouTube for the rest of the run and the remaining videos stay pending.

## Checking progress

```shell
docker compose exec postgres psql -U vta -c \
  "select count(*) total, count(downloaded_at) downloaded, count(transcribed_at) transcribed,
          count(evaluated_at) evaluated, count(*) filter (where worthy) worthy, count(written_at) written,
          count(last_error) errors from video"
```
