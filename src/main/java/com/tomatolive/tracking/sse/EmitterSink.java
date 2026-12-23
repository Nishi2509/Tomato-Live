package com.tomatolive.tracking.sse;

import java.io.IOException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** An {@link EventSink} writing to a servlet-async {@link SseEmitter}. */
final class EmitterSink implements EventSink {

    static final long RETRY_MS = 3000;

    private final SseEmitter emitter;

    EmitterSink(SseEmitter emitter) {
        this.emitter = emitter;
    }

    @Override
    public void send(Frame frame) throws IOException {
        SseEmitter.SseEventBuilder event = SseEmitter.event();
        if (frame.comment()) {
            event.comment(frame.data());
        } else {
            if (frame.retry()) {
                event.reconnectTime(RETRY_MS);
            }
            if (frame.id() != null) {
                event.id(frame.id());
            }
            event.name(frame.event()).data(frame.data());
        }
        emitter.send(event);
    }

    @Override
    public void complete() {
        try {
            emitter.complete();
        } catch (RuntimeException e) {
            // already finished (client gone, timeout): nothing left to end
        }
    }
}
