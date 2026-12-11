package com.paylite.payments.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class TimeConfig {
    //provide a system clock using the UTC timezone
    @Bean
    public Clock clock(){
        return Clock.systemUTC();
    }
}
