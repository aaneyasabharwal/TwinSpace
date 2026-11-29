package com.example.TwinSpace.scenario;

import com.example.TwinSpace.domain.RoomType;
import java.util.List;
import org.springframework.stereotype.Component;

/** A campus event: the seminar hall and a lecture theatre are packed beyond their rated capacity. */
@Component
public class HighOccupancyScenario extends AbstractScenario {

    public HighOccupancyScenario() {
        super("high-occupancy", "High occupancy event",
                "A guest lecture overfills the Seminar Hall and Lecture Theatre LT-1 while Computer Lab A and the "
                        + "library are full.",
                List.of("Over-capacity alerts in the Seminar Hall and LT-1", "CO₂ climbs towards 1000 ppm and beyond",
                        "Temperature and AC power rise with the extra body heat"),
                "Occupancy", 90, 1);
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        ctx.pick("203", RoomType.SEMINAR_HALL).ifPresent(r -> people(ctx, r, (int) Math.round(r.capacity * 1.15)));
        ctx.pick("G02", RoomType.LECTURE_HALL).ifPresent(r -> people(ctx, r, (int) Math.round(r.capacity * 1.1)));
        ctx.pick("101", RoomType.COMPUTER_LAB).ifPresent(r -> people(ctx, r, r.capacity));
        ctx.pick("204", RoomType.LIBRARY).ifPresent(r -> people(ctx, r, (int) Math.round(r.capacity * 0.95)));
        ctx.log("warn", "Scenario: high-occupancy event, rooms filling beyond their rated capacity");
    }
}
