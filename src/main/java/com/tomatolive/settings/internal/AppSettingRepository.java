package com.tomatolive.settings.internal;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the {@code app_setting} key/value table. */
@Repository
class AppSettingRepository {

    private final JdbcClient jdbc;

    AppSettingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<String> find(String key) {
        return jdbc.sql("SELECT value FROM app_setting WHERE key = :key")
                .param("key", key)
                .query(String.class)
                .optional();
    }

    void upsert(String key, String value) {
        jdbc.sql("""
                INSERT INTO app_setting (key, value) VALUES (:key, :value)
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()
                """).param("key", key).param("value", value).update();
    }
}
