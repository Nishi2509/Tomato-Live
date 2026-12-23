package com.tomatolive.qa;

import org.springframework.test.context.TestPropertySource;

/** The deployment's real 30 s offer timeout, four workers, as the evaluator's simulator will meet it. */
@TestPropertySource(
        properties = {"app.dispatch.workers=4", "app.dispatch.offer-timeout-seconds=30", "app.surge.interval-ms=5000"})
abstract class DispatchRealTtlQaBase extends QaSupport {}
