package com.coffeesoftware.vta;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots the whole application against the PostgreSQL from compose.yaml, without running the job.
 */
@SpringBootTest(properties = { "spring.batch.job.enabled=false", "spring.docker.compose.skip.in-tests=false" })
class VideosToArticlesApplicationTests {

    @Autowired
    JdbcClient db;

    @Test
    void contextLoadsAndSchemaIsMigrated() {
        assertThat(db.sql("select count(*) from video").query(Long.class).single()).isNotNegative();
    }

}
