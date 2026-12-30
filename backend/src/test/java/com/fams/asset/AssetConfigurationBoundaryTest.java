package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AssetConfigurationBoundaryTest {
    @Test
    void bothConfiguredValuesMustMeetMinimumLength() {
        String fixture = "x".repeat(32);
        String shortValue = "y".repeat(31);
        assertThatThrownBy(() -> new AssetSecretCodec(fixture, shortValue)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssetSecretCodec(shortValue, fixture)).isInstanceOf(IllegalArgumentException.class);
        var codec = new AssetSecretCodec(fixture, "z".repeat(32));
        assertThat(codec.decrypt(null)).isNull();
    }
}
