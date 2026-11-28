package com.agrihungry;

import org.springframework.boot.SpringApplication;

public class TestAgrihungryApplication {

    public static void main(String[] args) {
        SpringApplication.from(AgrihungryApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
