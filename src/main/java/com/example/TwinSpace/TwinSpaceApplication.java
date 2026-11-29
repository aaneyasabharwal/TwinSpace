package com.example.TwinSpace;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** TwinSpace: an interactive digital twin of a fictional academic building, driven by SIMULATED sensor data. */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
public class TwinSpaceApplication {

	public static void main(String[] args) {
		SpringApplication.run(TwinSpaceApplication.class, args);
	}

}
