package com.coffeesoftware.vta;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class GitHubTests {

    private final GitHub gitHub = new GitHub(
            new VtaProperties("x", Path.of("/tmp"), "yt-dlp", "ffmpeg", null, 0, 70, 1, 0, 3, 180,
                    "coffee-software-show", 45, 1000, "node"),
            null, null);

    @Test
    void bareNamesLiveInTheConfiguredOrganization() {
        assertThat(gitHub.url("2026-12-05-stream-source"))
            .isEqualTo("https://github.com/coffee-software-show/2026-12-05-stream-source");
    }

    @Test
    void ownerQualifiedNamesCanLiveAnywhere() {
        assertThat(gitHub.url("joshlong-attic/2026-12-10-bootiful-spring-ai-agents"))
            .isEqualTo("https://github.com/joshlong-attic/2026-12-10-bootiful-spring-ai-agents");
    }

}
