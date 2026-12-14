package com.coffeesoftware.vta;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * All SQL for the {@code video} table. Each pipeline stage finds the videos that are ready for it by looking at
 * which timestamps are set, so the job can be stopped and rerun at any point and simply picks up where it left off.
 */
@Repository
class Videos {

    record Video(String id, String title, String url, String audioPath, String transcript, Boolean worthy,
                 String verdict) {
    }

    private final JdbcClient db;

    private final VtaProperties properties;

    Videos(JdbcClient db, VtaProperties properties) {
        this.db = db;
        this.properties = properties;
    }

    void upsert(YouTube.Entry entry) {
        db.sql("""
                insert into video (id, title, url, duration_seconds) values (?, ?, ?, ?)
                on conflict (id) do update set title = excluded.title,
                    duration_seconds = coalesce(excluded.duration_seconds, video.duration_seconds)
                """).params(entry.id(), entry.title(), entry.url(), entry.durationSeconds()).update();
    }

    Video get(String id) {
        return db.sql("select id, title, url, audio_path, transcript, worthy, verdict from video where id = ?")
            .param(id)
            .query(Video.class)
            .single();
    }

    List<String> needingDownload() {
        return ids("transcribed_at is null and downloaded_at is null");
    }

    List<String> needingTranscription() {
        return ids("transcribed_at is null and downloaded_at is not null");
    }

    List<String> needingEvaluation() {
        return ids("transcribed_at is not null and evaluated_at is null");
    }

    List<String> needingArticle() {
        return ids("worthy and written_at is null");
    }

    private List<String> ids(String where) {
        return db.sql("select id from video where " + where + " and attempts < ? order by id")
            .param(properties.maxAttempts())
            .query(String.class)
            .list();
    }

    void downloaded(String id, String audioPath) {
        db.sql("update video set audio_path = ?, downloaded_at = now(), last_error = null, attempts = 0 where id = ?")
            .params(audioPath, id)
            .update();
    }

    void transcribed(String id, String transcript) {
        db.sql("""
                update video set transcript = ?, transcribed_at = now(), audio_path = null, last_error = null,
                    attempts = 0 where id = ?
                """).params(transcript, id).update();
    }

    void evaluated(String id, int score, boolean worthy, String verdict) {
        db.sql("""
                update video set score = ?, worthy = ?, verdict = ?, evaluated_at = now(), last_error = null,
                    attempts = 0 where id = ?
                """).params(score, worthy, verdict, id).update();
    }

    void written(String id, String title, String article, String path) {
        db.sql("""
                update video set article_title = ?, article = ?, article_path = ?, written_at = now(),
                    last_error = null, attempts = 0 where id = ?
                """).params(title, article, path, id).update();
    }

    void failed(String id, Throwable error) {
        var message = error.getClass().getSimpleName() + ": " + error.getMessage();
        db.sql("update video set last_error = ?, attempts = attempts + 1 where id = ?")
            .params(message.length() > 4000 ? message.substring(0, 4000) : message, id)
            .update();
    }

}
