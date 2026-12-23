package com.tomatolive.dispatch.surge;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.dispatch.surge.SurgeClassifier.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SurgeClassifierTests {

    @ParameterizedTest
    @CsvSource({"0.0, NORMAL", "0.99, NORMAL", "1.0, BUSY", "1.99, BUSY", "2.0, SURGE", "10.0, SURGE"})
    void thresholds(double ratio, SurgeLevel expected) {
        assertThat(SurgeClassifier.classify(ratio)).isEqualTo(expected);
    }

    @Test
    void risesImmediately() {
        State s = SurgeClassifier.next(State.INITIAL, 2.5);
        assertThat(s.level()).isEqualTo(SurgeLevel.SURGE);
        assertThat(SurgeClassifier.next(State.INITIAL, 1.2).level()).isEqualTo(SurgeLevel.BUSY);
    }

    @Test
    void fallsOnlyAfterThreeConsecutiveLowerReadings() {
        State s = SurgeClassifier.next(State.INITIAL, 3.0);
        s = SurgeClassifier.next(s, 0.2);
        assertThat(s.level()).isEqualTo(SurgeLevel.SURGE);
        s = SurgeClassifier.next(s, 0.2);
        assertThat(s.level()).isEqualTo(SurgeLevel.SURGE);
        s = SurgeClassifier.next(s, 0.2);
        assertThat(s.level()).isEqualTo(SurgeLevel.NORMAL);
    }

    @Test
    void fallsToTheHighestOfTheLowerReadings() {
        State s = SurgeClassifier.next(State.INITIAL, 3.0);
        s = SurgeClassifier.next(s, 1.5); // BUSY
        s = SurgeClassifier.next(s, 0.1);
        s = SurgeClassifier.next(s, 0.1);
        assertThat(s.level()).isEqualTo(SurgeLevel.BUSY);
    }

    @Test
    void aReadingAtTheCurrentLevelResetsTheStreak() {
        State s = SurgeClassifier.next(State.INITIAL, 2.5);
        s = SurgeClassifier.next(s, 0.5);
        s = SurgeClassifier.next(s, 0.5);
        s = SurgeClassifier.next(s, 2.0); // back up: the two lower readings are forgotten
        s = SurgeClassifier.next(s, 0.5);
        s = SurgeClassifier.next(s, 0.5);
        assertThat(s.level()).isEqualTo(SurgeLevel.SURGE);
    }

    @Test
    void noisyRatioAroundTheThresholdDoesNotFlap() {
        // hovers around 2.0 and 1.0; a naive classifier would change level on most readings
        double[] noisy = {2.1, 1.9, 2.2, 1.8, 2.05, 1.95, 2.3, 1.7, 2.0, 1.99, 2.4, 1.2, 2.1, 0.9, 2.2, 1.1, 2.0};
        State s = State.INITIAL;
        int naiveChanges = 0;
        int changes = 0;
        SurgeLevel naive = SurgeLevel.NORMAL;
        for (double ratio : noisy) {
            SurgeLevel before = s.level();
            s = SurgeClassifier.next(s, ratio);
            if (s.level() != before) {
                changes++;
            }
            SurgeLevel raw = SurgeClassifier.classify(ratio);
            if (raw != naive) {
                naiveChanges++;
                naive = raw;
            }
        }
        assertThat(naiveChanges).as("a naive classifier flaps").isGreaterThan(8);
        assertThat(changes).as("with hysteresis: one rise, never a fall").isEqualTo(1);
        assertThat(s.level()).isEqualTo(SurgeLevel.SURGE);
    }

    @Test
    void sustainedCalmStepsDownOneDecisionAtATime() {
        State s = SurgeClassifier.next(State.INITIAL, 5.0);
        int changes = 0;
        for (int i = 0; i < 9; i++) {
            SurgeLevel before = s.level();
            s = SurgeClassifier.next(s, 0.0);
            if (s.level() != before) {
                changes++;
            }
        }
        assertThat(s.level()).isEqualTo(SurgeLevel.NORMAL);
        assertThat(changes).isEqualTo(1);
    }
}
