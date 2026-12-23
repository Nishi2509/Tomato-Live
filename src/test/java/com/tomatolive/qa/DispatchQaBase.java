package com.tomatolive.qa;

import org.springframework.test.context.TestPropertySource;

/**
 * M3 black-box context: four real workers, the shortest offer TTL a deployment could set (2 s, the
 * smallest value the dev tests use) and a fast surge calculator. Subclasses share one Spring context.
 */
@TestPropertySource(
        properties = {"app.dispatch.workers=4", "app.dispatch.offer-timeout-seconds=2", "app.surge.interval-ms=1000"})
abstract class DispatchQaBase extends QaSupport {}
