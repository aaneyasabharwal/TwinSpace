package com.example.TwinSpace.sim;

import static org.junit.jupiter.api.Assertions.*;

import com.example.TwinSpace.sim.Alert.Kind;
import com.example.TwinSpace.sim.Alert.Severity;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** The alert lifecycle: de-duplication, escalation, de-escalation, acknowledgement and resolution. */
class AlertBookTest {

    private final List<String> log = new ArrayList<>();
    private AlertBook book;

    @BeforeEach
    void setUp() {
        book = new AlertBook((level, text) -> log.add(level + ": " + text));
    }

    private void raise(Severity sev) {
        book.raise("T:1", Kind.HIGH_TEMP, sev, 1L, null, "High temperature in Lab", "msg", "10:00");
    }

    @Test
    void aPersistingConditionUpdatesOneAlertInsteadOfRaisingMany() {
        for (int i = 0; i < 20; i++) raise(Severity.WARNING);
        assertEquals(1, book.activeCount());
        assertEquals(1, book.all().size());
        assertEquals(1, log.size(), "logged once, not every tick");
    }

    @Test
    void escalationClearsTheAcknowledgementAndDeEscalationFollowsTheReading() {
        raise(Severity.WARNING);
        long id = book.all().get(0).id();
        book.acknowledge(id);
        assertTrue(book.all().get(0).acknowledged());

        raise(Severity.CRITICAL);
        assertEquals("CRITICAL", book.all().get(0).severity());
        assertFalse(book.all().get(0).acknowledged(), "a worse condition needs attention again");
        assertEquals("CRITICAL", book.health(1));

        raise(Severity.WARNING);
        assertEquals("WARNING", book.all().get(0).severity(), "severity steps back down with the reading");
    }

    @Test
    void resolvingMovesTheAlertToHistory() {
        raise(Severity.WARNING);
        book.resolve("T:1", "10:30");
        assertEquals(0, book.activeCount());
        Dtos.AlertDto a = book.all().get(0);
        assertFalse(a.active());
        assertEquals("10:30", a.resolvedAt());
        assertEquals("OK", book.health(1));
        raise(Severity.WARNING);
        assertEquals(2, book.all().size(), "a new occurrence is a new alert");
    }

    @Test
    void alertsCarryARuleExplanation() {
        raise(Severity.WARNING);
        assertTrue(book.all().get(0).rule().contains("29 °C"));
        assertEquals("High temperature", book.all().get(0).kindLabel());
    }

    @Test
    void unknownAlertIdsAreRejected() {
        assertThrows(ResponseStatusException.class, () -> book.acknowledge(999));
    }
}
