package com.tomatolive.dispatch.race;

import com.tomatolive.dispatch.OfferCreated;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The simulated rider fleet of the race tests: reacts to a committed offer by accepting it after a
 * random delay (or ignoring it), and after an accept picks the order up and delivers it, all through
 * the real HTTP API. Delays are drawn from a seeded {@link Random}, so a run can be reproduced.
 */
final class RiderApp implements AutoCloseable {

    interface Http {
        int accept(UUID rider, UUID offer);

        int status(UUID rider, UUID order, String to);
    }

    final AtomicInteger accepted = new AtomicInteger();
    final AtomicInteger lateOrLost = new AtomicInteger();
    final AtomicInteger ignored = new AtomicInteger();
    final AtomicInteger delivered = new AtomicInteger();
    final AtomicInteger unexpected = new AtomicInteger();
    final Map<UUID, Integer> acceptedBy = new ConcurrentHashMap<>();

    private final Http http;
    private final Random random;
    private final double ignoreRate;
    private final int maxAcceptDelayMs;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(16);

    RiderApp(Http http, long seed, double ignoreRate, int maxAcceptDelayMs) {
        this.http = http;
        this.random = new Random(seed);
        this.ignoreRate = ignoreRate;
        this.maxAcceptDelayMs = maxAcceptDelayMs;
    }

    /** Called on a worker thread after the offer committed: only schedules, never blocks it. */
    void onOffer(OfferCreated offer) {
        int acceptDelay;
        int pickupDelay;
        int deliverDelay;
        boolean ignore;
        synchronized (random) {
            ignore = random.nextDouble() < ignoreRate;
            acceptDelay = maxAcceptDelayMs == 0 ? 0 : random.nextInt(maxAcceptDelayMs);
            pickupDelay = 50 + random.nextInt(200);
            deliverDelay = 50 + random.nextInt(200);
        }
        if (ignore) {
            ignored.incrementAndGet();
            return;
        }
        scheduler.schedule(
                () -> {
                    int status = http.accept(offer.riderId(), offer.offerId());
                    if (status == 200) {
                        accepted.incrementAndGet();
                        acceptedBy.merge(offer.riderId(), 1, Integer::sum);
                        scheduler.schedule(
                                () -> pickUpAndDeliver(offer, deliverDelay), pickupDelay, TimeUnit.MILLISECONDS);
                    } else if (status == 410 || status == 409) {
                        lateOrLost.incrementAndGet();
                    } else {
                        unexpected.incrementAndGet();
                    }
                },
                acceptDelay,
                TimeUnit.MILLISECONDS);
    }

    private void pickUpAndDeliver(OfferCreated offer, int deliverDelay) {
        if (http.status(offer.riderId(), offer.orderId(), "PICKED_UP") != 200) {
            unexpected.incrementAndGet();
            return;
        }
        scheduler.schedule(
                () -> {
                    if (http.status(offer.riderId(), offer.orderId(), "DELIVERED") == 200) {
                        delivered.incrementAndGet();
                    } else {
                        unexpected.incrementAndGet();
                    }
                },
                deliverDelay,
                TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
