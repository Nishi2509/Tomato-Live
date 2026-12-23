package com.tomatolive;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTests {

    /**
     * The shared integration-test base classes live in the test package {@code
     * com.tomatolive.support}, which is also the {@code support} module. Every module's tests extend
     * them, so counting them as module code would close a cycle through support's real dependencies.
     */
    private static final DescribedPredicate<JavaClass> TEST_FIXTURES = DescribedPredicate.describe(
            "shared test fixtures",
            c -> c.getFullName().equals("com.tomatolive.support.IntegrationTest")
                    || c.getFullName().equals("com.tomatolive.support.TestcontainersConfig")
                    || c.getFullName().startsWith("com.tomatolive.support.TestcontainersConfig$"));

    @Test
    void moduleBoundariesAreRespected() {
        ApplicationModules.of(TomatoLiveApplication.class, TEST_FIXTURES).verify();
    }
}
