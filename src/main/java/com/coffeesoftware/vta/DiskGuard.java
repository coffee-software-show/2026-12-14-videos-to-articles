package com.coffeesoftware.vta;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

/**
 * Refuses to let the pipeline fill the disk. Every stage that writes to disk calls {@link #check()} first; when
 * free space drops below {@code vta.min-free-disk-gb} it throws {@link DiskSpaceException}, which the steps never
 * swallow, so the job fails and stops instead of skipping ahead to the next video.
 */
@Component
class DiskGuard {

    static final class DiskSpaceException extends RuntimeException {

        DiskSpaceException(String message) {
            super(message);
        }

    }

    private static final Logger log = LoggerFactory.getLogger(DiskGuard.class);

    private static final long GB = 1024L * 1024 * 1024;

    private final VtaProperties properties;

    DiskGuard(VtaProperties properties) {
        this.properties = properties;
    }

    long freeGb() {
        try {
            var dir = properties.dataDirectory();
            Files.createDirectories(dir);
            return Files.getFileStore(dir).getUsableSpace() / GB;
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void check() {
        var free = freeGb();
        if (free < properties.minFreeDiskGb()) {
            var message = "only " + free + " GB free on the disk holding " + properties.dataDirectory()
                    + " (minimum is " + properties.minFreeDiskGb() + " GB); stopping the job";
            log.error(message);
            throw new DiskSpaceException(message);
        }
    }

}
