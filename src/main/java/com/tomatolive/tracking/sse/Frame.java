package com.tomatolive.tracking.sse;

/**
 * One thing to write to a stream: a named event, or a comment (the heartbeat).
 *
 * @param id SSE id (the per-order sequence); null for none
 * @param event event name; null for a comment
 * @param data JSON payload, or the comment text
 * @param retry whether to send {@code retry: 3000} first (the first frame of a stream)
 * @param last the stream ends after this frame
 */
record Frame(String id, String event, String data, boolean retry, boolean last) {

    static Frame event(String id, String event, String data) {
        return new Frame(id, event, data, false, "end".equals(event));
    }

    static Frame heartbeat() {
        return new Frame(null, null, " hb", false, false);
    }

    boolean comment() {
        return event == null;
    }

    Frame withId(String newId) {
        return new Frame(newId, event, data, retry, last);
    }

    Frame withRetry() {
        return new Frame(id, event, data, true, last);
    }
}
