package com.tomatolive.settings.internal;

import com.tomatolive.settings.DeliverySettings;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** The stored delivery radius wins over {@code app.delivery.max-km}. */
@Service
class DeliverySettingsService implements DeliverySettings {

    static final String MAX_KM_KEY = "delivery.max_km";
    static final double MIN_KM = 1;
    static final double MAX_KM = 100;

    private final CachedSetting<Double> setting;

    DeliverySettingsService(AppSettingRepository settings, @Value("${app.delivery.max-km:10}") double configuredKm) {
        if (!inRange(configuredKm)) {
            throw new IllegalStateException("DELIVERY_MAX_KM must be between 1 and 100, was " + configuredKm);
        }
        this.setting = new CachedSetting<>(
                settings, MAX_KM_KEY, configuredKm, DeliverySettingsService::parse, km -> Double.toString(km));
    }

    @Override
    public double maxDeliveryKm() {
        return setting.get();
    }

    void update(double km) {
        setting.update(km);
    }

    /** False for NaN and the infinities too. */
    private static boolean inRange(double km) {
        return km >= MIN_KM && km <= MAX_KM;
    }

    private static Optional<Double> parse(String stored) {
        try {
            return Optional.of(Double.parseDouble(stored)).filter(DeliverySettingsService::inRange);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
