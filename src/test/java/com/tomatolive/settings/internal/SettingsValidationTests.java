package com.tomatolive.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** REQ-021, REQ-022: bad configuration stops startup; a bad stored value falls back to the configured one. */
class SettingsValidationTests {

    private static final List<Integer> CONFIGURED = List.of(2000, 4000, 6000);

    private final AppSettingRepository repository = mock(AppSettingRepository.class);

    @Test
    void aBadDeliveryMaxKmStopsStartup() {
        for (double bad : new double[] {0, 0.9, 100.1, -5, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThatThrownBy(() -> new DeliverySettingsService(repository, bad))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("DELIVERY_MAX_KM");
        }
    }

    @Test
    void badRadiusStepsStopStartup() {
        for (List<Integer> bad : List.of(
                List.<Integer>of(),
                List.of(499),
                List.of(20_001),
                List.of(2000, 2000),
                List.of(4000, 2000),
                List.of(1000, 2000, 3000, 4000, 5000, 6000))) {
            assertThatThrownBy(() -> new DispatchSettingsService(repository, bad))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("DISPATCH_RADIUS_STEPS_M");
        }
    }

    @Test
    void anInvalidStoredDeliveryRadiusFallsBack() {
        for (String stored : List.of("abc", "", "NaN", "Infinity", "0", "101", "-3")) {
            when(repository.find(anyString())).thenReturn(Optional.of(stored));
            assertThat(new DeliverySettingsService(repository, 7).maxDeliveryKm())
                    .as(stored)
                    .isEqualTo(7);
        }
    }

    @Test
    void invalidStoredRadiusStepsFallBack() {
        for (String stored :
                List.of("abc", "", "2000,", "2000,NaN", "4000,2000", "100", "30000", "1000,2000,3000,4000,5000,6000")) {
            when(repository.find(anyString())).thenReturn(Optional.of(stored));
            assertThat(new DispatchSettingsService(repository, CONFIGURED).radiusStepsMeters())
                    .as(stored)
                    .isEqualTo(CONFIGURED);
        }
    }

    @Test
    void theStoredValueIsReadOnceEvenWhenItIsInvalid() {
        when(repository.find(anyString())).thenReturn(Optional.of("abc"));
        DispatchSettingsService service = new DispatchSettingsService(repository, CONFIGURED);

        service.radiusStepsMeters();
        service.radiusStepsMeters();

        verify(repository, times(1)).find(DispatchSettingsService.RADIUS_STEPS_KEY);
    }
}
