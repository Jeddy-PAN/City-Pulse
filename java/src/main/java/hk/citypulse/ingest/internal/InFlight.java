package hk.citypulse.ingest.internal;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 正在执行的任务（任务 ID → 租约令牌），用于续租。 */
@org.springframework.stereotype.Component
class InFlight {

    private final ConcurrentHashMap<UUID, UUID> tokens = new ConcurrentHashMap<>();

    void add(UUID taskId, UUID token) {
        tokens.put(taskId, token);
    }

    void remove(UUID taskId) {
        tokens.remove(taskId);
    }

    Map<UUID, UUID> snapshot() {
        return Map.copyOf(tokens);
    }
}
