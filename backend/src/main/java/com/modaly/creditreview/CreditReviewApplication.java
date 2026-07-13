package com.modaly.creditreview;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
@ConfigurationPropertiesScan
public class CreditReviewApplication {
  public static void main(String[] args) {
    if (System.getProperty("debug") == null) {
      System.setProperty("debug", System.getenv().getOrDefault("APP_DEBUG", "false"));
    }
    SpringApplication.run(CreditReviewApplication.class, args);
  }
}
