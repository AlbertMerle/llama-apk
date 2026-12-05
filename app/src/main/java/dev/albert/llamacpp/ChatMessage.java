package dev.albert.llamacpp;

import java.util.concurrent.atomic.AtomicLong;

/** One bubble in the single in-memory conversation. */
final class ChatMessage {

    static final int USER = 0;
    static final int ASSISTANT = 1;
    static final int SYSTEM = 2;

    private static final AtomicLong NEXT_ID = new AtomicLong(1);

    final long id = NEXT_ID.getAndIncrement();
    final int role;

    String content = "";
    String reasoning = "";
    boolean streaming;
    boolean error;

    ChatMessage(int role) {
        this.role = role;
    }
}
