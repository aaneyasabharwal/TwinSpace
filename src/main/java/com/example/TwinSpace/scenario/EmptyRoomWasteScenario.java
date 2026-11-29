package com.example.TwinSpace.scenario;

import com.example.TwinSpace.domain.DeviceStatus;
import com.example.TwinSpace.domain.DeviceType;
import com.example.TwinSpace.domain.RoomType;
import java.util.List;
import org.springframework.stereotype.Component;

/** Everything is left running in an empty computer lab, with the smart controller off. */
@Component
public class EmptyRoomWasteScenario extends AbstractScenario {

    private boolean smartModeBefore;

    public EmptyRoomWasteScenario() {
        super("empty-room-waste", "Empty room energy waste",
                "Computer Lab B is empty but its ACs, lights, projector and workstations were left on. Smart energy "
                        + "mode is paused so nothing switches them off automatically.",
                List.of("Energy-waste alert after 30 simulated minutes", "Several kW drawn by an empty room",
                        "Shows up in the room's energy ranking in Analytics"),
                "Energy", 90, 5);
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        smartModeBefore = ctx.smartMode();
        ctx.setSmartMode(false);
        ctx.pick("102", RoomType.COMPUTER_LAB).ifPresent(r -> {
            people(ctx, r, 0);
            ctx.devices(r).stream()
                    .filter(d -> d.status == DeviceStatus.OFF && d.type != DeviceType.SENSOR)
                    .forEach(d -> device(ctx, d, DeviceStatus.ON));
            ctx.log("warn", "Scenario: devices left running in empty " + r.name);
        });
    }

    @Override
    protected void doRevert(ScenarioContext ctx) {
        ctx.setSmartMode(smartModeBefore);
    }
}
