package com.example.TwinSpace;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class TwinSpaceApplication {

	public static void main(String[] args) {
		SpringApplication.run(TwinSpaceApplication.class, args);
	}

}
