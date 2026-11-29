package com.example.TwinSpace.scenario;

import java.util.List;
import org.springframework.stereotype.Component;

/** An evacuation drill: everybody leaves the building, then returns to the timetable. */
@Component
public class EmergencyDrillScenario extends AbstractScenario {

    public EmergencyDrillScenario() {
        super("emergency-drill", "Emergency drill",
                "A fire-evacuation drill: every room empties within a few simulated minutes, then people return "
                        + "when the drill ends.",
                List.of("Building occupancy falls to zero", "CO₂ falls back towards outdoor levels",
                        "Devices left on in empty rooms show up as energy waste"),
                "Safety", 30, 7);
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        ctx.setEvacuation(true);
        ctx.log("warn", "Scenario: emergency drill, building evacuating");
    }

    @Override
    protected void doRevert(ScenarioContext ctx) {
        ctx.setEvacuation(false);
    }
}
