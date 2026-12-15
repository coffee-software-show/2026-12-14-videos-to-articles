package com.coffeesoftware.vta;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class VideosToArticlesApplication {

	public static void main(String[] args) {
		// a batch job: exit with the job's status when it is done, rather than idling on lingering client threads
		System.exit(SpringApplication.exit(SpringApplication.run(VideosToArticlesApplication.class, args)));
	}

}
