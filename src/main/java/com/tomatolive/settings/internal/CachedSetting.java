package com.tomatolive.settings.internal;

import java.util.Optional;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One {@code app_setting} value: the stored row wins over the configured default. It is read on hot
 * paths, so it is cached; the cache is per instance, which matches the single-instance deployment. A
 * stored value that does not parse (a hand-edited row) is reported once and the default is used.
 */
final class CachedSetting<T> {

    private static final Logger log = LoggerFactory.getLogger(CachedSetting.class);

    private final AppSettingRepository repository;
    private final String key;
    private final T configured;
    private final Function<String, Optional<T>> parser;
    private final Function<T, String> formatter;
    private volatile T cached;

    CachedSetting(
            AppSettingRepository repository,
            String key,
            T configured,
            Function<String, Optional<T>> parser,
            Function<T, String> formatter) {
        this.repository = repository;
        this.key = key;
        this.configured = configured;
        this.parser = parser;
        this.formatter = formatter;
    }

    T get() {
        T value = cached;
        return value != null ? value : load();
    }

    /** Must not run inside a caller's transaction: the cache is refreshed as soon as the row is written. */
    synchronized void update(T value) {
        repository.upsert(key, formatter.apply(value));
        cached = value;
    }

    /** Synchronized with {@link #update} so a slow first read can not overwrite a newer value. */
    private synchronized T load() {
        if (cached == null) {
            cached = repository.find(key).map(this::parseStored).orElse(configured);
        }
        return cached;
    }

    private T parseStored(String stored) {
        return parser.apply(stored).orElseGet(() -> {
            log.warn("Stored setting {} has the invalid value '{}'; using the configured {}", key, stored, configured);
            return configured;
        });
    }
}
