package com.tomatolive.tracking.sse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;
import tools.jackson.databind.json.JsonMapper;

/** The hub's threading contract, without Redis or HTTP: slow clients, overflow, cleanup. */
@Timeout(20)
class TrackHubTests {

    /** Records frames; optionally blocks every write until released (a client that stopped reading). */
    static final class Sink implements EventSink {
        final BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
        final AtomicBoolean completed = new AtomicBoolean();
        final CountDownLatch writeGate;
        final CountDownLatch entered = new CountDownLatch(1);
        final boolean failWrites;

        Sink(CountDownLatch writeGate, boolean failWrites) {
            this.writeGate = writeGate;
            this.failWrites = failWrites;
        }

        static Sink normal() {
            return new Sink(null, false);
        }

        @Override
        public void send(Frame frame) throws IOException {
            if (failWrites) {
                throw new IOException("broken pipe");
            }
            entered.countDown();
            if (writeGate != null) {
                try {
                    writeGate.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            frames.add(frame);
        }

        @Override
        public void complete() {
            completed.set(true);
        }
    }

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final RedisMessageListenerContainer container = mock(RedisMessageListenerContainer.class);
    private ExecutorService executor;
    private TrackHub hub;
    private final UUID order = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        executor = Executors.newFixedThreadPool(4);
        hub = new TrackHub(container, executor, mapper, 4);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    private void redisMessage(UUID orderId, int id, String event) {
        String body = "{\"id\":" + id + ",\"event\":\"" + event + "\",\"data\":{\"n\":" + id + "}}";
        hub.onMessage(
                new DefaultMessage(
                        (TrackHub.CHANNEL_PREFIX + orderId).getBytes(StandardCharsets.UTF_8),
                        body.getBytes(StandardCharsets.UTF_8)),
                null);
    }

    private static List<String> ids(Sink sink, int count) throws InterruptedException {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Frame f = sink.frames.poll(5, TimeUnit.SECONDS);
            assertThat(f).as("frame #" + i).isNotNull();
            out.add(f.id());
        }
        return out;
    }

    @Test
    void messageReachesOnlyTheClientsOfThatOrder() throws Exception {
        Sink mine = Sink.normal();
        Sink other = Sink.normal();
        hub.register(order, mine);
        hub.register(UUID.randomUUID(), other);

        redisMessage(order, 1, "location");

        Frame f = mine.frames.poll(5, TimeUnit.SECONDS);
        assertThat(f).isNotNull();
        assertThat(f.event()).isEqualTo("location");
        assertThat(f.id()).isEqualTo("1");
        assertThat(f.data()).isEqualTo("{\"n\":1}");
        assertThat(other.frames).isEmpty();
    }

    /** BUG-011: Redis delivered id 9 before id 8; the client must never be shown an id lower than one it has. */
    @Test
    void anIdNeverGoesBackwardsEvenWhenEventsArriveOutOfOrder() throws Exception {
        Sink sink = Sink.normal();
        hub.register(order, sink);

        redisMessage(order, 7, "location");
        redisMessage(order, 9, "location");
        redisMessage(order, 8, "location");
        redisMessage(order, 10, "location");

        List<String> ids = ids(sink, 4);
        assertThat(ids.stream().map(Long::parseLong)).isSorted();
        assertThat(ids).containsExactly("7", "9", "9", "10");
    }

    /** A late event keeps its payload (it may be the status or the end), only its id is held up. */
    @Test
    void aLateEventIsStillDeliveredAndTheEndStillEndsTheStream() throws Exception {
        Sink sink = Sink.normal();
        TrackHub.Client client = hub.register(order, sink, false);
        hub.offerFirst(client, Frame.event("9", "snapshot", "{}").withRetry());

        redisMessage(order, 8, "end");

        Frame snapshot = sink.frames.poll(5, TimeUnit.SECONDS);
        Frame end = sink.frames.poll(5, TimeUnit.SECONDS);
        assertThat(snapshot.id()).isEqualTo("9");
        assertThat(end).isNotNull();
        assertThat(end.event()).isEqualTo("end");
        assertThat(end.id()).isEqualTo("9");
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(sink.completed::get);
    }

    @Test
    void subscribesOncePerOrderAndUnsubscribesWhenTheLastClientLeaves() {
        ChannelTopic topic = new ChannelTopic(TrackHub.CHANNEL_PREFIX + order);
        TrackHub.Client a = hub.register(order, Sink.normal());
        TrackHub.Client b = hub.register(order, Sink.normal());
        verify(container, timeout(2000).times(1)).addMessageListener(hub, topic);

        hub.release(a);
        hub.release(b);
        hub.release(b); // idempotent
        verify(container, timeout(2000).times(1)).removeMessageListener(hub, topic);
        verify(container, times(1)).addMessageListener(hub, topic);
        assertThat(hub.connections()).isZero();
        assertThat(hub.hasClients(order)).isFalse();
    }

    @Test
    void aFailedSubscribeIsRetriedOnTheNextTick() {
        doThrow(new IllegalStateException("redis down"))
                .doNothing()
                .when(container)
                .addMessageListener(any(MessageListener.class), any(Topic.class));

        hub.register(order, Sink.normal());

        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> {
            hub.heartbeat(); // the retry hook
            return mockingDetails(container).getInvocations().stream()
                            .filter(i -> i.getMethod().getName().equals("addMessageListener"))
                            .count()
                    >= 2;
        });
        assertThat(hub.connections()).isEqualTo(1);
    }

    @Test
    void subscribingNeverRunsOnTheCallerThread() {
        Thread caller = Thread.currentThread();
        java.util.concurrent.atomic.AtomicReference<Thread> ran = new java.util.concurrent.atomic.AtomicReference<>();
        org.mockito.Mockito.doAnswer(i -> {
                    ran.set(Thread.currentThread());
                    return null;
                })
                .when(container)
                .addMessageListener(any(MessageListener.class), any(Topic.class));

        hub.register(order, Sink.normal());

        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> ran.get() != null);
        assertThat(ran.get()).isNotSameAs(caller);
    }

    @Test
    void aClientThatStopsReadingDoesNotBlockTheOthers() throws Exception {
        CountDownLatch neverReads = new CountDownLatch(1);
        Sink stuck = new Sink(neverReads, false);
        Sink healthy = Sink.normal();
        hub.register(order, stuck);
        hub.register(order, healthy);

        // the "Redis thread" (this one) must return immediately however many frames arrive
        // (each frame is consumed by the healthy client before the next arrives: its queue never fills,
        // while the stuck client's 4-frame queue does)
        int total = 50;
        List<String> got = new ArrayList<>();
        for (int i = 1; i <= total; i++) {
            redisMessage(order, i, "location");
            got.addAll(ids(healthy, 1));
        }

        assertThat(got).hasSize(total).first().isEqualTo("1");
        assertThat(got.get(total - 1)).isEqualTo(Integer.toString(total));
        // the stuck client overflowed its 4-frame queue and was dropped, which ended its stream
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> hub.connections() == 1);
        Awaitility.await().atMost(Duration.ofSeconds(5)).untilTrue(stuck.completed);
        assertThat(hub.dropped()).isEqualTo(1);
        neverReads.countDown();
    }

    @Test
    void aDeadClientIsRemovedAndItsStreamEnded() {
        Sink dead = new Sink(null, true);
        Sink healthy = Sink.normal();
        hub.register(order, dead);
        hub.register(order, healthy);

        redisMessage(order, 1, "location");

        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> hub.connections() == 1);
        Awaitility.await().atMost(Duration.ofSeconds(5)).untilTrue(dead.completed);
        assertThat(healthy.frames).hasSize(1);
        assertThat(hub.dropped()).isZero();
    }

    @Test
    void theEndEventCompletesTheStreamAndFreesTheSubscription() throws Exception {
        Sink sink = Sink.normal();
        hub.register(order, sink);

        redisMessage(order, 1, "status");
        redisMessage(order, 2, "end");

        assertThat(ids(sink, 2)).containsExactly("1", "2");
        Awaitility.await().atMost(Duration.ofSeconds(5)).untilTrue(sink.completed);
        assertThat(hub.connections()).isZero();
        verify(container, timeout(2000)).removeMessageListener(hub, new ChannelTopic(TrackHub.CHANNEL_PREFIX + order));
    }

    @Test
    void snapshotJumpsAheadOfFramesThatAreStillQueued() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        Sink sink = new Sink(gate, false);
        TrackHub.Client client = hub.register(order, sink);
        redisMessage(order, 5, "location"); // taken by the writer, which then waits at the gate
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> sink.entered.getCount() == 0);
        redisMessage(order, 6, "location"); // stays queued
        // an id lower than the one already written is raised to it (BUG-011); the order of frames is what is tested
        hub.offerFirst(client, Frame.event("0", "snapshot", "{}"));
        gate.countDown();

        List<Frame> frames = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            frames.add(sink.frames.poll(5, TimeUnit.SECONDS));
        }
        assertThat(frames).extracting(Frame::event).containsExactly("location", "snapshot", "location");
        assertThat(frames).extracting(Frame::id).containsExactly("5", "5", "6");
    }

    @Test
    void heartbeatGoesToEveryClientAsAComment() throws Exception {
        Sink a = Sink.normal();
        Sink b = Sink.normal();
        hub.register(order, a);
        hub.register(UUID.randomUUID(), b);

        hub.heartbeat();

        assertThat(a.frames.poll(5, TimeUnit.SECONDS).comment()).isTrue();
        assertThat(b.frames.poll(5, TimeUnit.SECONDS).comment()).isTrue();
    }

    @Test
    void aRepeatOfWhatTheClientHasIsSkippedAndNothingFollowsEnd() throws Exception {
        Sink sink = Sink.normal();
        TrackHub.Client c = hub.register(order, sink);
        c.sawSnapshot("READY", null);

        assertThat(c.accept("status", "READY", null, false)).as("same status").isFalse();
        assertThat(c.accept("status", "READY", "r1", false))
                .as("rider assigned")
                .isTrue();
        assertThat(c.accept("status", "READY", "r1", false))
                .as("repeat of the assignment")
                .isFalse();
        assertThat(c.accept("status", "READY", null, true))
                .as("a note always passes")
                .isTrue();
        assertThat(c.accept("status", "PICKED_UP", null, false)).isTrue();
        assertThat(c.accept("location", null, null, false)).isTrue();
        assertThat(c.accept("end", "DELIVERED", null, false)).isTrue();
        assertThat(c.accept("location", null, null, false)).as("after end").isFalse();
        assertThat(c.accept("status", "DELIVERED", null, false)).as("after end").isFalse();
        assertThat(c.accept("end", "DELIVERED", null, false)).as("second end").isFalse();
    }

    @Test
    void aLiveStatusAlreadyCaughtUpIsNotSentTwice() throws Exception {
        Sink sink = Sink.normal();
        TrackHub.Client c = hub.register(order, sink);
        c.sawSnapshot("READY", null);
        // the catch-up got there first
        assertThat(c.accept("status", "READY", "r1", false)).isTrue();

        String body = "{\"id\":1,\"event\":\"status\",\"data\":{\"status\":\"READY\",\"rider_id\":\"r1\"}}";
        hub.onMessage(
                new DefaultMessage(
                        (TrackHub.CHANNEL_PREFIX + order).getBytes(StandardCharsets.UTF_8),
                        body.getBytes(StandardCharsets.UTF_8)),
                null);
        redisMessage(order, 2, "location");

        assertThat(ids(sink, 1)).containsExactly("2");
    }

    @Test
    void anUnreadableMessageIsIgnored() throws Exception {
        Sink sink = Sink.normal();
        hub.register(order, sink);

        hub.onMessage(
                new DefaultMessage(
                        (TrackHub.CHANNEL_PREFIX + order).getBytes(StandardCharsets.UTF_8),
                        "not json".getBytes(StandardCharsets.UTF_8)),
                null);
        redisMessage(order, 1, "status");

        assertThat(ids(sink, 1)).containsExactly("1");
    }
}
