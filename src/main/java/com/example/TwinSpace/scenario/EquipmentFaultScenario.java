package com.example.TwinSpace.scenario;

import com.example.TwinSpace.domain.DeviceStatus;
import com.example.TwinSpace.domain.DeviceType;
import com.example.TwinSpace.domain.RoomType;
import java.util.List;
import org.springframework.stereotype.Component;

/** Every AC unit in a full lecture theatre fails. */
@Component
public class EquipmentFaultScenario extends AbstractScenario {

    public EquipmentFaultScenario() {
        super("equipment-fault", "Equipment fault",
                "All three AC units in Lecture Theatre LT-1 fail while 100 students are in a lecture.",
                List.of("Device-fault alerts for the failed ACs", "Room temperature climbs past 29 °C",
                        "High-temperature alert, and an anomaly alert for the unusually fast rise"),
                "Equipment", 120, 4);
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        ctx.pick("G02", RoomType.LECTURE_HALL).ifPresent(r -> {
            people(ctx, r, Math.min(100, r.capacity));
            ctx.devices(r).stream().filter(d -> d.type == DeviceType.AC)
                    .forEach(d -> device(ctx, d, DeviceStatus.FAULT));
            ctx.log("alert", "Scenario: AC failure in " + r.name);
        });
    }
}
