package com.tomatolive.dispatch.worker;

import org.springframework.test.context.TestPropertySource;

/** Real worker threads and a short offer timeout. Subclasses share one Spring context. */
@TestPropertySource(properties = {"app.dispatch.workers=8", "app.dispatch.offer-timeout-seconds=2"})
abstract class LiveDispatchBase extends DispatchTestBase {}
