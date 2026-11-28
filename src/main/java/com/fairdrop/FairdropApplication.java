package com.fairdrop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FairdropApplication {

    public static void main(String[] args) {
        SpringApplication.run(FairdropApplication.class, args);
    }
}
