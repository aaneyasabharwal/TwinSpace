package com.example.TwinSpace.scenario;

import java.util.List;
import org.springframework.stereotype.Component;

/** The baseline: the building follows its synthetic timetable with normal weather and working equipment. */
@Component
public class NormalDayScenario extends AbstractScenario {

    public NormalDayScenario() {
        super("normal-day", "Normal academic day",
                "Baseline operation: rooms follow the synthetic weekday timetable, the weather follows its usual "
                        + "daily curve and all equipment works.",
                List.of("Ends any running scenario", "Clears head-count and ventilation overrides",
                        "Repairs faulty devices and restores normal weather"),
                "Baseline", 0, 0);
    }

    @Override
    public boolean isBaseline() {
        return true;
    }

    @Override
    protected void doApply(ScenarioContext ctx) {
        ctx.resetToBaseline();
    }
}
