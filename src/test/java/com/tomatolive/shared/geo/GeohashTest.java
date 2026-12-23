package com.tomatolive.shared.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class GeohashTest {

    @Test
    void matchesPublishedReferenceValues() {
        assertThat(Geohash.encode(57.64911, 10.40744, 11)).isEqualTo("u4pruydqqvj");
        assertThat(Geohash.encode(42.6, -5.6, 5)).isEqualTo("ezs42");
    }

    @Test
    void cellIsFiveCharacters() {
        assertThat(Geohash.cell(12.9716, 77.5946)).hasSize(5).isEqualTo("tdr1v");
        assertThat(Geohash.cell(new GeoPoint(12.9716, 77.5946))).isEqualTo(Geohash.cell(12.9716, 77.5946));
    }

    @Test
    void rejectsOutOfRange() {
        assertThatThrownBy(() -> Geohash.encode(91, 0, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Geohash.encode(0, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GeoPoint(0, 181)).isInstanceOf(IllegalArgumentException.class);
    }
}
