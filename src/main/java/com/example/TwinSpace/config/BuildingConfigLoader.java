package com.example.TwinSpace.config;

import java.io.IOException;
import java.io.InputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import tools.jackson.databind.json.JsonMapper;

/** Loads and validates the demo building description so other beans can depend on a {@link BuildingConfig}. */
@Configuration
public class BuildingConfigLoader {

    @Bean
    public BuildingConfig buildingConfig(
            @Value("${twinspace.building-config:classpath:building/demo-building.json}") Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return read(in);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read building configuration " + resource, e);
        }
    }

    /** Parses a building description (also used directly by unit tests). */
    public static BuildingConfig read(InputStream in) {
        BuildingConfig c = JsonMapper.builder().build().readValue(in, BuildingConfig.class);
        if (c.timetable() == null) {
            c = new BuildingConfig(c.building(), c.metresPerUnit(), c.ceilingHeightM(), TimetableConfig.defaults(),
                    c.floors(), c.historyIncidents());
        }
        return c.validate();
    }
}
