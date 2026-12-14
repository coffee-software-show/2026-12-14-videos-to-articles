create table video
(
    id               varchar(32) primary key,
    title            text        not null,
    url              text        not null,
    duration_seconds integer,
    discovered_at    timestamptz not null default now(),
    audio_path       text,
    downloaded_at    timestamptz,
    transcript       text,
    transcribed_at   timestamptz,
    score            integer,
    worthy           boolean,
    verdict          text,
    evaluated_at     timestamptz,
    article_title    text,
    article          text,
    article_path     text,
    written_at       timestamptz,
    last_error       text,
    attempts         integer     not null default 0
);
