package com.coffeesoftware.vta;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PipelineTests {

    @Test
    void shortTranscriptsAreSampledWhole() {
        assertThat(Pipeline.sample("hello")).isEqualTo("hello");
    }

    @Test
    void longTranscriptsAreSampledAtTheStartMiddleAndEnd() {
        var transcript = "A".repeat(5000) + "M".repeat(5000) + "Z".repeat(5000);
        var sample = Pipeline.sample(transcript);
        assertThat(sample).startsWith("AAA").contains("MMM").endsWith("ZZZ");
        assertThat(sample.length()).isLessThan(transcript.length());
    }

}
