package com.example.TwinSpace.sim;

import com.example.TwinSpace.sim.Alert.Kind;
import com.example.TwinSpace.sim.Alert.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The alert lifecycle: raise (or update) an alert for a condition key, resolve it when the condition clears,
 * acknowledge it. Keeps a bounded history of resolved alerts. Not thread-safe; used under the engine lock.
 */
final class AlertBook {

    private static final int MAX_HISTORY = 300;

    private final List<Alert> alerts = new ArrayList<>();
    private final Map<String, Alert> active = new HashMap<>();
    private final BiConsumer<String, String> log;
    private long nextId = 1;

    /** @param log receives (level, text) entries for the activity log */
    AlertBook(BiConsumer<String, String> log) {
        this.log = log;
    }

    void raise(String key, Kind kind, Severity sev, Long roomId, Long deviceId, String title, String message, String at) {
        Alert a = active.get(key);
        if (a == null) {
            a = new Alert(nextId++, key, kind, sev, roomId, deviceId, title, message, at);
            alerts.add(a);
            active.put(key, a);
            if (alerts.size() > MAX_HISTORY) alerts.remove(0);
            log.accept(sev == Severity.CRITICAL ? "alert" : "warn", title + ": " + message);
            return;
        }
        if (sev.ordinal() > a.severity.ordinal()) {
            a.acknowledged = false;
            log.accept("alert", "Escalated: " + title);
        }
        // Severity always reflects the current reading: an alert can also step back down (critical → warning).
        a.severity = sev;
        a.title = title;
        a.message = message;
    }

    void resolve(String key, String at) {
        Alert a = active.remove(key);
        if (a != null) {
            a.active = false;
            a.resolvedAt = at;
            log.accept("ok", "Resolved: " + a.title);
        }
    }

    /** Resolves every active alert matching the predicate (e.g. alerts for a room that was deleted). */
    void resolveIf(java.util.function.Predicate<Alert> test, String at) {
        for (Alert a : new ArrayList<>(active.values())) if (test.test(a)) resolve(a.key, at);
    }

    void acknowledge(long id) {
        alerts.stream().filter(a -> a.id == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No alert " + id))
                .acknowledged = true;
    }

    /** Drops resolved alerts (used after generating history so the live session starts clean). */
    void forgetResolved() {
        alerts.removeIf(a -> !a.active);
    }

    int activeCount() {
        return active.size();
    }

    /** Worst active severity for a room, or "OK". */
    String health(long roomId) {
        Severity worst = null;
        for (Alert a : active.values()) {
            if (Objects.equals(a.roomId, roomId) && (worst == null || a.severity.ordinal() > worst.ordinal())) worst = a.severity;
        }
        return worst == null ? "OK" : worst.name();
    }

    /** Newest first: every active alert plus recent resolved ones, at most {@code limit}. */
    List<Dtos.AlertDto> recent(int limit, int resolvedLimit) {
        List<Dtos.AlertDto> out = new ArrayList<>();
        for (int i = alerts.size() - 1; i >= 0 && out.size() < limit; i--) {
            Alert a = alerts.get(i);
            if (a.active || out.size() < resolvedLimit) out.add(a.toDto());
        }
        return out;
    }

    List<Dtos.AlertDto> all() {
        List<Dtos.AlertDto> out = new ArrayList<>();
        for (int i = alerts.size() - 1; i >= 0; i--) out.add(alerts.get(i).toDto());
        return out;
    }
}
