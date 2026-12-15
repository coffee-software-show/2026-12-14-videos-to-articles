package com.coffeesoftware.vta;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

/**
 * The editorial brain: matches videos to their code, decides whether a transcript is worth turning into an
 * article, and if so, writes it.
 */
@Component
class Editor {

    /**
     * @param score     0-100; how good an article this transcript would make
     * @param reasoning a few sentences explaining the score
     */
    record Evaluation(int score, String reasoning) {
    }

    /** What the model returns. */
    record Draft(String title, String markdown) {
    }

    /**
     * A finished article.
     * @param removedCodeBlocks code blocks that never matched the repository, even after asking for fixes, and
     *                          were cut from the article
     */
    record Article(String title, String markdown, int removedCodeBlocks) {
    }

    /**
     * @param repository the name of the matching repository, or "none"
     * @param reason     one or two sentences explaining the choice
     */
    record RepositoryMatch(String repository, String reason) {
    }

    private static final String MATCH = """
            A YouTube video and a list of GitHub repositories from the same channel are below.
            The channel host usually publishes one repository with the code they write in a video, named with a
            date and a few keywords, and dated within a few weeks of the video. Many videos have no repository:
            interviews, conference talks by other people, keynotes, news, reports, opinion pieces, and videos
            where the host does not write code.

            Use the transcript excerpts to judge what the video really is. If the host is not building
            code in the video, answer "none". Otherwise pick the repository that holds the code for THIS video,
            and only when its name or description is about the same specific topic; being close in date is not
            enough on its own. If unsure, answer "none": a wrong repository is much worse than no repository.
            Answer with the exact repository name or "none".

            VIDEO
            Title: {title}
            Uploaded: {uploaded}
            Description: {description}

            EXCERPTS FROM THE TRANSCRIPT (beginning, middle and end)
            {transcript}

            CANDIDATE REPOSITORIES (date | name | description)
            {candidates}
            """;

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
            {code_guidance}
            - The transcript is machine generated; silently fix obvious mis-hearings of technical terms
              (for example "spring boot", "GraalVM", "Kotlin", "JDBC").
            - Never use the em dash character; use a plain hyphen instead.
            - Put each full sentence on its own line in the Markdown source.
            - End with a short wrap-up and a link back to the video{repository_link}.
            - Do not include a top-level "#" title in the markdown; return the title separately.

            TRANSCRIPT:
            {transcript}
            {source}
            """;

    private static final String CODE_FROM_TRANSCRIPT = """
            - Code accuracy matters more than anything else. Include a fenced code block (with a language tag)
              only when the transcript makes the exact code clear: identifiers, annotations and structure the
              speaker actually says or reads out. Never guess at annotations, class names, method signatures,
              dependency names or configuration keys. When the speaker shows code on screen without reading it
              out, describe what it does in prose instead of writing code. A correct article with less code beats
              a code-heavy article with invented code.""";

    private static final String CODE_FROM_REPOSITORY = """
            - The complete source code shown in the video is provided below, from the repository at
              {repository_url}. It is the source of truth for every code block. Use fenced code blocks (with a
              language tag) generously, quoting the real code from the repository, trimmed to the relevant
              part with imports and boilerplate left out. Walk through the code in the order the speaker
              builds and explains it, and connect each block to the speaker's explanation.
            - First check that the repository really is the code for this video. If its code clearly has
              nothing to do with what the transcript describes, ignore the repository entirely, do not link
              it, and only include code the transcript makes unambiguous.
            - Never write code that is not in the repository. If the speaker describes something that the
              repository does not contain, describe it in prose. Use the repository's real names for classes,
              methods, dependencies and configuration keys, even when the transcript mis-hears them.""";

    private static final Logger log = LoggerFactory.getLogger(Editor.class);

    private static final int FIX_ATTEMPTS = 2;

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

    RepositoryMatch match(String title, String uploaded, String description, String transcript, String candidates) {
        return ai.prompt()
            .user(u -> u.text(MATCH)
                .param("title", title)
                .param("uploaded", uploaded)
                .param("description", description)
                .param("transcript", transcript)
                .param("candidates", candidates))
            .call()
            .entity(RepositoryMatch.class);
    }

    /**
     * Writes the article. When {@code repositoryUrl} and {@code source} are given, the article quotes the real code
     * from the repository; otherwise it only includes code the transcript makes unambiguous.
     */
    Article write(String title, String url, String transcript, String repositoryUrl, String source) {
        var withCode = repositoryUrl != null && source != null && !source.isBlank();
        var draft = draft(title, url, transcript, repositoryUrl, source, withCode, "");
        if (!withCode)
            return new Article(draft.title(), draft.markdown(), 0);

        // the model is told to quote only real code, but it sometimes invents plausible code anyway, so check
        // every block against the repository; ask for a fix with the offending blocks, and cut what remains
        for (var attempt = 1; attempt <= FIX_ATTEMPTS; attempt++) {
            var unverified = CodeCheck.unverified(draft.markdown(), source);
            if (unverified.isEmpty())
                return new Article(draft.title(), draft.markdown(), 0);
            log.info("\"{}\": {} code block(s) not found in {}; asking for a fix (attempt {})", title,
                    unverified.size(), repositoryUrl, attempt);
            draft = draft(title, url, transcript, repositoryUrl, source, true, feedback(unverified));
        }
        var unverified = CodeCheck.unverified(draft.markdown(), source);
        if (!unverified.isEmpty())
            log.warn("\"{}\": removing {} code block(s) that are still not in {}", title, unverified.size(),
                    repositoryUrl);
        return new Article(draft.title(), CodeCheck.without(draft.markdown(), unverified), unverified.size());
    }

    private Draft draft(String title, String url, String transcript, String repositoryUrl, String source,
            boolean withCode, String feedback) {
        var draft = ai.prompt()
            .user(u -> u.text(WRITE)
                .param("title", title)
                .param("url", url)
                .param("transcript", transcript)
                .param("code_guidance", withCode ? CODE_FROM_REPOSITORY.replace("{repository_url}", repositoryUrl)
                        : CODE_FROM_TRANSCRIPT)
                .param("repository_link", withCode ? " and to the code at " + repositoryUrl : "")
                .param("source", (withCode ? "\nSOURCE CODE FROM " + repositoryUrl + ":\n" + source : "") + feedback))
            .call()
            .entity(Draft.class);
        return new Draft(plain(draft.title()), plain(draft.markdown()));
    }

    private static String feedback(java.util.List<CodeCheck.Block> unverified) {
        var text = new StringBuilder("""

                IMPORTANT - YOUR PREVIOUS DRAFT INVENTED CODE.
                These code blocks from your previous draft do not appear in the repository source above:

                """);
        for (var block : unverified)
            text.append("```").append(block.language()).append('\n').append(block.code()).append("```\n\n");
        text.append("""
                Write the article again. Every code block must be copied verbatim (apart from indentation) from
                the repository source above, trimmed to the relevant lines. Where the repository has no code for
                something the speaker discusses, explain it in prose with no code block.
                """);
        return text.toString();
    }

    /** Normalizes the assorted dashes and hyphens models like to emit to a plain hyphen. */
    static String plain(String text) {
        return text.replaceAll("[\\u2010\\u2011\\u2012\\u2013\\u2014\\u2015\\u2212]", "-");
    }

}
