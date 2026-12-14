package com.coffeesoftware.vta;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class VideosToArticlesApplication {

	public static void main(String[] args) {
		SpringApplication.run(VideosToArticlesApplication.class, args);
	}

}
