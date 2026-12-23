/**
 * Surge-aware assignment (ADR-0014): a read-only calculator classifies each geohash-5 cell as
 * NORMAL, BUSY or SURGE from demand and supply and keeps the result in Redis; a candidate policy
 * widens the search radius accordingly. Exposed to other modules as {@code SurgeQueries}.
 */
@NamedInterface("surge")
package com.tomatolive.dispatch.surge;

import org.springframework.modulith.NamedInterface;
