package com.example.TwinSpace.sim;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Keeps the open Server-Sent-Event connections and pushes each snapshot to them. */
@Component
public class StreamHub {
    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    public SseEmitter open(Dtos.Snapshot first) {
        SseEmitter emitter = new SseEmitter(0L);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        emitters.add(emitter);
        if (first != null) send(emitter, first);
        return emitter;
    }

    public void publish(Dtos.Snapshot snapshot) {
        for (SseEmitter emitter : emitters) send(emitter, snapshot);
    }

    private void send(SseEmitter emitter, Dtos.Snapshot snapshot) {
        try {
            emitter.send(SseEmitter.event().name("snapshot").data(snapshot, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            emitters.remove(emitter);
        }
    }
}
