package com.coffeesoftware.vta;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiskGuardTests {

    @TempDir
    Path dir;

    private DiskGuard guard(long minFreeGb) {
        return new DiskGuard(new VtaProperties("x", dir, "yt-dlp", "ffmpeg", null, 0, 70, 1, minFreeGb, 3, 180, "org", 45, 1000, "node"));
    }

    @Test
    void passesWhenThereIsRoom() {
        assertThatCode(() -> guard(0).check()).doesNotThrowAnyException();
    }

    @Test
    void stopsWhenTheDiskIsTooFull() {
        assertThatThrownBy(() -> guard(Long.MAX_VALUE / (1024L * 1024 * 1024)).check())
            .isInstanceOf(DiskGuard.DiskSpaceException.class)
            .hasMessageContaining("stopping the job");
    }

}
