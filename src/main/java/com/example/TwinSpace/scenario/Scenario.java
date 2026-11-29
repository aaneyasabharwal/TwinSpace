package com.example.TwinSpace.scenario;

import java.util.List;

/**
 * A reproducible "what-if" situation for the digital twin. A scenario changes the inputs of the simulation
 * (weather, people, ventilation, equipment state); the physics then produces the consequences, so alerts,
 * analytics and forecasts react exactly as they would to a real event.
 *
 * Implementations are Spring beans; the engine discovers them all through {@code List<Scenario>}.
 */
public interface Scenario {

    /** Stable identifier used in the API, e.g. {@code "heatwave"}. */
    String id();

    String title();

    String description();

    /** What the operator should expect to see while it runs. */
    List<String> expectedEffects();

    /** Short grouping label for the UI, e.g. "Environment", "Equipment". */
    String category();

    /** Default run time in simulated minutes; 0 means "until stopped". */
    int defaultDurationMinutes();

    /** Display order in the scenario panel. */
    int order();

    /** The baseline scenario does not "run": activating it restores normal operation. */
    default boolean isBaseline() {
        return false;
    }

    /** Applies the scenario's effects. Deterministic: the same building always gets the same changes. */
    void apply(ScenarioContext ctx);

    /** Undoes exactly what {@link #apply} changed. */
    void revert(ScenarioContext ctx);
}
