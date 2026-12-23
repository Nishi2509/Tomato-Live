package com.tomatolive.dispatch.surge;

import java.util.List;

/**
 * Read side of the surge state, for dispatch, tracking and support. Never throws: when the state
 * can not be read (Redis down, key expired, flag off) every cell is NORMAL.
 */
public interface SurgeQueries {

    /** Level of a geohash-5 cell; NORMAL when unknown. */
    SurgeLevel levelOf(String cell);

    /** Every cell with a live surge key, highest ratio first. */
    List<SurgeSnapshot> cells();

    /** ETA dispatch buffer (minutes) for the cell's current level. */
    default int etaBufferMinutes(String cell) {
        return levelOf(cell).etaBufferMinutes();
    }
}
