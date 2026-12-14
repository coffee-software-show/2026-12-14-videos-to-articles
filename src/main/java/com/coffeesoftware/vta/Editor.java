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
            A skilled writer will rewrite it into an article, so judge the SUBSTANCE, not the delivery.
            Spoken transcripts always ramble, repeat themselves, contain filler, and refer to things on screen;
            the writer fixes all of that. Do not lower the score for those things.

            Ask: is there enough real technical teaching here (concepts, APIs, code, configuration, a demo that
            is explained, trade-offs, opinions grounded in experience) for a useful standalone article?

            Score from 0 to 100:
            - 80-100: a real tutorial or deep dive; a developer would learn something concrete.
            - 60-79: some useful technical content, but short or shallow; maybe a brief article.
            - 0-59: little to write about: trailers, teasers, livestream small talk, announcements with no
              substance, music, or a transcript that is garbled or mostly empty.

            Explain your reasoning in two to four sentences.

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
            - Be thorough: cover every substantive point, step and insight in the transcript, in the order
              that teaches best. A long, dense video deserves a long article (1500 to 3000 words); a short one
              a shorter article. Do not summarize away the details; they are the value.
            - Use headings and short paragraphs.
            - Code accuracy matters more than anything else. Include a fenced code block (with a language tag)
              only when the transcript makes the exact code clear: identifiers, annotations and structure the
              speaker actually says or reads out. Never guess at annotations, class names, method signatures,
              dependency names or configuration keys. When the speaker shows code on screen without reading it
              out, describe what it does in prose instead of writing code. A correct article with less code beats
              a code-heavy article with invented code.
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
        return new Article(plain(article.title()), plain(article.markdown()));
    }

    /** Normalizes the assorted dashes and hyphens models like to emit to a plain hyphen. */
    static String plain(String text) {
        return text.replaceAll("[\\u2010\\u2011\\u2012\\u2013\\u2014\\u2015\\u2212]", "-");
    }

}
