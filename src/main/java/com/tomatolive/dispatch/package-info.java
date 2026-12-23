/**
 * Dispatch: the job queue and worker, candidate selection, offers and (T-012) accept, decline and
 * assignments. Race-critical SQL is explicit and guarded (ADR-0007, ADR-0008).
 */
package com.tomatolive.dispatch;
