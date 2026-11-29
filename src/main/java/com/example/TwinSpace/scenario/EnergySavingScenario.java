package com.example.TwinSpace.scenario;

import com.example.TwinSpace.domain.Room;
import com.example.TwinSpace.domain.RoomType;
import java.util.List;
import org.springframework.stereotype.Component;

/** Building-wide efficiency measures: smart shut-off plus warmer AC setpoints. */
@Component
public class EnergySavingScenario extends AbstractScenario {

    public static final double SAVING_SETPOINT = 25.5;
    private boolean smartModeBefore;

    public EnergySavingScenario() {
        super("energy-saving", "Energy saving mode",
                "Turns on smart energy mode (devices in rooms empty for 15 minutes switch off) and raises AC "
                        + "setpoints to 25.5 °C everywhere except the server room.",
                List.of("Lower building power within a simulated hour", "Rooms run about 1.5 °C warmer",
                        "Fewer energy-waste alerts"),
                "Energy", 0, 6);
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        smartModeBefore = ctx.smartMode();
        ctx.setSmartMode(true);
        for (Room r : ctx.rooms()) {
            if (r.type != RoomType.SERVER_ROOM && r.type != RoomType.UTILITY && r.setpoint < SAVING_SETPOINT) {
                setpoint(ctx, r, SAVING_SETPOINT);
            }
        }
        ctx.log("action", "Scenario: energy saving mode, smart shut-off on and setpoints raised to 25.5 °C");
    }

    @Override
    protected void doRevert(ScenarioContext ctx) {
        ctx.setSmartMode(smartModeBefore);
    }
}
