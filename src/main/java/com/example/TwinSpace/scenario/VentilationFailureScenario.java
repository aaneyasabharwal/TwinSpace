package com.example.TwinSpace.scenario;

import com.example.TwinSpace.domain.RoomType;
import java.util.List;
import org.springframework.stereotype.Component;

/** The air-handling unit serving Computer Lab A and Classroom 104 fails during a busy session. */
@Component
public class VentilationFailureScenario extends AbstractScenario {

    public static final double FAILED_VENTILATION = 0.15;

    public VentilationFailureScenario() {
        super("ventilation-failure", "Ventilation failure",
                "The air-handling unit for Computer Lab A and Classroom 104 stops, cutting fresh air to 15% while "
                        + "both rooms are in use.",
                List.of("CO₂ rises steadily in both rooms and passes 1000 ppm", "Humidity creeps up",
                        "Air-quality alerts, and possibly an anomaly alert for the fast CO₂ rise"),
                "Environment", 120, 3);
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        ctx.pick("101", RoomType.COMPUTER_LAB).ifPresent(r -> {
            ventilation(ctx, r, FAILED_VENTILATION);
            people(ctx, r, (int) Math.round(r.capacity * 0.9));
        });
        ctx.pick("104", RoomType.CLASSROOM).ifPresent(r -> {
            ventilation(ctx, r, FAILED_VENTILATION);
            people(ctx, r, (int) Math.round(r.capacity * 0.85));
        });
        ctx.log("alert", "Scenario: ventilation failure in Computer Lab A and Classroom 104");
    }
}
