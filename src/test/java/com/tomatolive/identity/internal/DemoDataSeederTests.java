package com.tomatolive.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class DemoDataSeederTests {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);

    private DemoDataSeeder seeder(String profile, String adminPassword) {
        when(encoder.encode(anyString())).thenAnswer(i -> "hash:" + i.getArgument(0));
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profile);
        // Run the transaction callback inline.
        TransactionTemplate tx = new TransactionTemplate() {
            @Override
            public void executeWithoutResult(Consumer<TransactionStatus> action) {
                action.accept(null);
            }
        };
        return new DemoDataSeeder(jdbc, encoder, tx, env, adminPassword);
    }

    private boolean adminInsertedWith(String hash) {
        try {
            verifyUser("admin@tomato.test", hash, "ADMIN", "Demo Admin");
            return true;
        } catch (AssertionError e) {
            return false;
        }
    }

    private void verifyUser(String email, String hash, String role, String name) {
        verify(jdbc).update(anyString(), ArgumentMatchers.<Object>any(), eq(email), eq(hash), eq(role), eq(name));
    }

    @Test
    void prodWithoutAdminPasswordSkipsAdminButSeedsOthers() {
        seeder("prod", "").run(null);

        assertThat(adminInsertedWith("hash:Demo@12345")).isFalse();
        verifyUser("customer1@tomato.test", "hash:Demo@12345", "CUSTOMER", "Demo Customer One");
    }

    @Test
    void prodWithAdminPasswordUsesIt() {
        seeder("prod", "S3cret-admin").run(null);

        assertThat(adminInsertedWith("hash:S3cret-admin")).isTrue();
        verifyUser("rider1@tomato.test", "hash:Demo@12345", "RIDER", "Demo Rider 1");
    }

    @Test
    void nonProdFallsBackToDefaultPassword() {
        seeder("local", "").run(null);

        assertThat(adminInsertedWith("hash:Demo@12345")).isTrue();
    }
}
