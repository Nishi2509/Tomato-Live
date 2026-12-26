package com.tomatolive.settings.internal;

import com.tomatolive.settings.DispatchSettings;
import com.tomatolive.shared.config.AppProperties;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** The stored rider search radius steps win over {@code app.dispatch.radius-steps-m}. */
@Service
class DispatchSettingsService implements DispatchSettings {

    static final String RADIUS_STEPS_KEY = "dispatch.radius_steps_m";
    static final int MIN_STEPS = 1;
    static final int MAX_STEPS = 5;
    static final int MIN_RADIUS_M = 500;
    static final int MAX_RADIUS_M = 20_000;

    private final CachedSetting<List<Integer>> setting;

    @Autowired
    DispatchSettingsService(AppSettingRepository settings, AppProperties props) {
        this(settings, props.dispatch().radiusStepsM());
    }

    DispatchSettingsService(AppSettingRepository settings, List<Integer> configured) {
        if (!valid(configured)) {
            throw new IllegalStateException("DISPATCH_RADIUS_STEPS_M must be 1 to 5 strictly ascending values from"
                    + " 500 to 20000 metres, was " + configured);
        }
        this.setting = new CachedSetting<>(
                settings,
                RADIUS_STEPS_KEY,
                List.copyOf(configured),
                DispatchSettingsService::parse,
                steps -> steps.stream().map(String::valueOf).collect(Collectors.joining(",")));
    }

    @Override
    public List<Integer> radiusStepsMeters() {
        return setting.get();
    }

    /** The caller has checked {@link #valid}. */
    void update(List<Integer> stepsM) {
        setting.update(List.copyOf(stepsM));
    }

    static boolean valid(List<Integer> stepsM) {
        if (stepsM == null || stepsM.size() < MIN_STEPS || stepsM.size() > MAX_STEPS) {
            return false;
        }
        int previous = 0;
        for (Integer step : stepsM) {
            if (step == null || step < MIN_RADIUS_M || step > MAX_RADIUS_M || step <= previous) {
                return false;
            }
            previous = step;
        }
        return true;
    }

    private static Optional<List<Integer>> parse(String stored) {
        try {
            List<Integer> steps = Arrays.stream(stored.split(",", -1))
                    .map(s -> Integer.valueOf(s.trim()))
                    .toList();
            return Optional.of(steps).filter(DispatchSettingsService::valid);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
