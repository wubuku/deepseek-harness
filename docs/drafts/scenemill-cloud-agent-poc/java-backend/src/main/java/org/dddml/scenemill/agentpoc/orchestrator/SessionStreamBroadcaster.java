package org.dddml.scenemill.agentpoc.orchestrator;

import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Lightweight in-memory live-stream fan-out for SSE Replay-then-Tail reconnects.
 * PostgreSQL remains the sole durability authority; this broadcaster only relays
 * live frames for active turns on the current Java instance.
 */
@Component
public class SessionStreamBroadcaster {

    public record LiveFrame(Integer seq, String rawJson, boolean terminal) {}

    private final ConcurrentHashMap<String, Set<Consumer<LiveFrame>>> subscribers = new ConcurrentHashMap<>();

    public AutoCloseable subscribe(String tenantId, String sessionId, Consumer<LiveFrame> consumer) {
        String key = key(tenantId, sessionId);
        subscribers.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet()).add(consumer);
        return () -> {
            Set<Consumer<LiveFrame>> set = subscribers.get(key);
            if (set != null) {
                set.remove(consumer);
                if (set.isEmpty()) {
                    subscribers.remove(key, set);
                }
            }
        };
    }

    public void publish(String tenantId, String sessionId, Integer seq, String rawJson, boolean terminal) {
        Set<Consumer<LiveFrame>> set = subscribers.get(key(tenantId, sessionId));
        if (set == null || set.isEmpty()) return;
        LiveFrame frame = new LiveFrame(seq, rawJson, terminal);
        for (Consumer<LiveFrame> sub : set) {
            try {
                sub.accept(frame);
            } catch (Exception ignored) {
                // Individual subscriber disconnect must not affect other listeners or the worker turn
            }
        }
    }

    private static String key(String tenantId, String sessionId) {
        return tenantId + "::" + sessionId;
    }
}
