package com.tomatolive.dispatch.application;

import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** BATCHING_ENABLED=false: loaded riders are eligible on capacity alone and no route is kept. */
@Component
@ConditionalOnProperty(prefix = "app.dispatch", name = "batching-enabled", havingValue = "false")
class NoBatching implements BatchingAdvisor {

    @Override
    public List<Candidate> filter(DispatchContext context, List<Candidate> eligible) {
        return eligible;
    }

    @Override
    public List<Candidate> rerank(DispatchContext context, List<Candidate> ranked) {
        return ranked;
    }

    @Override
    public void routeChanged(UUID riderId) {
        // nothing to keep
    }
}
