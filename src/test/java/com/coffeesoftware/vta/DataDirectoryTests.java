package com.coffeesoftware.vta;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The data root comes from the VTA_DATA_DIRECTORY environment variable when it is set.
 */
@SpringBootTest(properties = { "spring.batch.job.enabled=false", "spring.docker.compose.skip.in-tests=false",
        "VTA_DATA_DIRECTORY=/tmp/vta-data-directory-test" })
class DataDirectoryTests {

    @Autowired
    VtaProperties properties;

    @Test
    void dataDirectoryComesFromTheEnvironment() {
        assertThat(properties.dataDirectory()).isEqualTo(Path.of("/tmp/vta-data-directory-test"));
        assertThat(properties.articlesDirectory()).isEqualTo(Path.of("/tmp/vta-data-directory-test/articles"));
    }

}
