package com.example.TwinSpace.scenario;

import java.util.List;
import org.springframework.stereotype.Component;

/** Outdoor temperature 7 °C above normal: ACs work harder and poorly cooled rooms overheat. */
@Component
public class HeatwaveScenario extends AbstractScenario {

    public static final double OFFSET = 7;

    public HeatwaveScenario() {
        super("heatwave", "Heatwave",
                "A simulated heatwave raises the outdoor temperature by 7 °C above its normal daily curve.",
                List.of("Indoor temperatures drift up, fastest in rooms without running ACs",
                        "AC power and building load rise", "High-temperature alerts in busy rooms"),
                "Environment", 240, 2);
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        ctx.setOutdoorOffset(OFFSET);
        ctx.log("warn", "Scenario: heatwave, outdoor temperature +7 °C");
    }

    @Override
    protected void doRevert(ScenarioContext ctx) {
        ctx.setOutdoorOffset(0);
    }
}
