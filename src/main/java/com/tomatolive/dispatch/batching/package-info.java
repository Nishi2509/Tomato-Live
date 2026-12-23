/**
 * Order batching (ADR-0014, T-021): a rider who already holds one order may be offered a second,
 * compatible one. Pure geometry in {@link com.tomatolive.dispatch.batching.BatchingPolicy} and
 * {@link com.tomatolive.dispatch.batching.RoutePlanner}; reads only, plus the Redis route key after commit.
 */
package com.tomatolive.dispatch.batching;
