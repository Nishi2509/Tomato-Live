package com.tomatolive.tracking.sse;

import java.io.IOException;

/** Where a client's frames go. The production implementation wraps an {@code SseEmitter}. */
interface EventSink {

    /** Blocking write. An IOException means the client is gone. */
    void send(Frame frame) throws IOException;

    /** Ends the stream. Must tolerate being called on an already finished stream. */
    void complete();
}
