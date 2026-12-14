package com.coffeesoftware.vta;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EditorTests {

    @Test
    void normalizesFancyDashesToPlainHyphens() {
        assertThat(Editor.plain("Hard‑coded — really – yes")).isEqualTo("Hard-coded - really - yes");
    }

}
