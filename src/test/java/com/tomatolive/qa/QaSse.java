package com.tomatolive.qa;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A plain-HTTP SSE reader for the QA suites (java.net.http, like a curl -N). Records every event with
 * its arrival time, counts heartbeat comments and notices the end of the stream.
 */
public final class QaSse implements AutoCloseable {

    public record Event(String name, String id, String data, long atNanos) {
        public JsonNode json() {
            return JSON.readTree(data);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    public final int status;
    public final java.net.http.HttpHeaders headers;
    public final BlockingQueue<Event> queue = new LinkedBlockingQueue<>();
    public final List<Event> all = new CopyOnWriteArrayList<>();
    public final AtomicInteger comments = new AtomicInteger();
    public final CompletableFuture<Void> ended = new CompletableFuture<>();
    public volatile String retry;
    public final String errorBody;
    private final InputStream body;

    private QaSse(HttpResponse<InputStream> response) throws IOException {
        this.status = response.statusCode();
        this.headers = response.headers();
        this.body = response.body();
        if (status != 200) {
            this.errorBody = new String(body.readAllBytes(), StandardCharsets.UTF_8);
            ended.complete(null);
            return;
        }
        this.errorBody = null;
        Thread t = new Thread(this::read, "qa-sse-reader");
        t.setDaemon(true);
        t.start();
    }

    /** Connects with a Bearer header (when {@code bearer} is not null) to {@code url}. */
    public static QaSse connect(String url, String bearer, Map<String, String> extraHeaders) {
        try {
            HttpRequest.Builder request =
                    HttpRequest.newBuilder(URI.create(url)).header("Accept", "text/event-stream");
            if (bearer != null) {
                request.header("Authorization", "Bearer " + bearer);
            }
            extraHeaders.forEach(request::header);
            return new QaSse(HTTP.send(request.build(), HttpResponse.BodyHandlers.ofInputStream()));
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    public static QaSse connect(String url, String bearer) {
        return connect(url, bearer, Map.of());
    }

    private void read() {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String name = null;
            String id = null;
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty()) {
                    if (name != null || data.length() > 0) {
                        Event e = new Event(name, id, data.toString(), System.nanoTime());
                        all.add(e);
                        queue.add(e);
                    }
                    name = null;
                    id = null;
                    data.setLength(0);
                } else if (line.startsWith(":")) {
                    comments.incrementAndGet();
                } else if (line.startsWith("event:")) {
                    name = line.substring(6).strip();
                } else if (line.startsWith("id:")) {
                    id = line.substring(3).strip();
                } else if (line.startsWith("retry:")) {
                    retry = line.substring(6).strip();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring(5).strip());
                }
            }
        } catch (IOException e) {
            // closed by either side
        } finally {
            ended.complete(null);
        }
    }

    /** Next event or null after the timeout. */
    public Event poll(Duration timeout) {
        try {
            return queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Reads events until one with {@code name} arrives (returned last in the list) or the timeout; null when none. */
    public List<Event> until(String name, Duration timeout) {
        List<Event> seen = new ArrayList<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            Event e = poll(Duration.ofNanos(Math.max(1_000_000, deadline - System.nanoTime())));
            if (e == null) {
                break;
            }
            seen.add(e);
            if (name.equals(e.name())) {
                return seen;
            }
        }
        return null;
    }

    /** First event matching the predicate, discarding earlier ones; null on timeout. */
    public Event awaitMatching(java.util.function.Predicate<Event> p, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            Event e = poll(Duration.ofNanos(Math.max(1_000_000, deadline - System.nanoTime())));
            if (e == null) {
                return null;
            }
            if (p.test(e)) {
                return e;
            }
        }
        return null;
    }

    public boolean hasEnded(Duration timeout) {
        try {
            ended.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public List<String> names() {
        return all.stream().map(Event::name).toList();
    }

    @Override
    public void close() {
        try {
            body.close();
        } catch (IOException e) {
            // gone
        }
    }
}
