package com.tomatolive.settings;

import java.util.List;

/** The rider search radius steps in force (REQ-022). */
public interface DispatchSettings {

    /** Search radii in metres, strictly ascending, tried in order until a rider can be offered the order. */
    List<Integer> radiusStepsMeters();
}
