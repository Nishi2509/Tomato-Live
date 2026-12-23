package com.tomatolive.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class JwtKeysTests {

    @Test
    void prodRefusesBlankSecret() {
        assertThatThrownBy(() -> JwtKeys.resolve("", true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JwtKeys.resolve("   ", true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JwtKeys.resolve(null, true)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anyProfileRefusesShortSecret() {
        assertThatThrownBy(() -> JwtKeys.resolve("short", true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JwtKeys.resolve("short", false)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JwtKeys.resolve("x".repeat(31), true)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void acceptsThirtyTwoBytes() {
        assertThat(JwtKeys.resolve("x".repeat(32), true).getEncoded()).hasSize(32);
    }

    @Test
    void nonProdBlankGetsRandomNonEmptyKeyDifferentEachTime() {
        var a = JwtKeys.resolve("", false);
        var b = JwtKeys.resolve(null, false);
        assertThat(a.getEncoded()).hasSize(32).isNotEqualTo(b.getEncoded());
    }
}
