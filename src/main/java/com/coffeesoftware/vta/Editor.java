package com.coffeesoftware.vta;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

/**
 * The editorial brain: decides whether a transcript is worth turning into an article, and if so, writes it.
 */
@Component
class Editor {

    /**
     * @param score     0-100; how good an article this transcript would make
     * @param reasoning a few sentences explaining the score
     */
    record Evaluation(int score, String reasoning) {
    }

    record Article(String title, String markdown) {
    }

    private static final String EVALUATE = """
            You are the editor of a technical blog for Java and Spring developers.
            Below is the auto-generated transcript of a video titled "{title}".
            Decide how good a standalone written article this video would make.

            Score from 0 to 100:
            - 80-100: substantial, coherent technical teaching (concepts, code, demos with explanation) that
              would make a useful article on its own.
            - 50-79: some useful technical content, but thin, rambling, or heavily dependent on visuals.
            - 0-49: little to write about: trailers, short teasers, mostly chit-chat, announcements with no
              substance, music, or a transcript that is garbled or mostly empty.

            Be strict and honest. Briefly explain your reasoning in two to four sentences.

            TRANSCRIPT:
            {transcript}
            """;

    private static final String WRITE = """
            Turn the following video transcript into a polished technical blog article in Markdown.
            The video is titled "{title}" and is available at {url}.

            Guidelines:
            - Write in the first person as the speaker, keeping their tone, enthusiasm and humor, but tighten
              it up: no filler, no "um", no "in this video", no "like and subscribe".
            - Lead with a short hook that says why the topic matters, then teach it step by step.
            - Use headings, short paragraphs, and fenced code blocks (with a language tag) wherever the
              speaker shows or describes code or configuration. Reconstruct code faithfully from what is said;
              never invent APIs that are not mentioned in the transcript.
            - The transcript is machine generated; silently fix obvious mis-hearings of technical terms
              (for example "spring boot", "GraalVM", "Kotlin", "JDBC").
            - Never use the em dash character; use a plain hyphen instead.
            - Put each full sentence on its own line in the Markdown source.
            - End with a short wrap-up and a link back to the video.
            - Do not include a top-level "#" title in the markdown; return the title separately.

            TRANSCRIPT:
            {transcript}
            """;

    private final ChatClient ai;

    Editor(ChatClient.Builder builder) {
        this.ai = builder.build();
    }

    Evaluation evaluate(String title, String transcript) {
        return ai.prompt()
            .user(u -> u.text(EVALUATE).param("title", title).param("transcript", transcript))
            .call()
            .entity(Evaluation.class);
    }

    Article write(String title, String url, String transcript) {
        var article = ai.prompt()
            .user(u -> u.text(WRITE).param("title", title).param("url", url).param("transcript", transcript))
            .call()
            .entity(Article.class);
        return new Article(article.title(), article.markdown().replace('—', '-'));
    }

}
