package com.paylite.payments.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TimeConfig {
    /**
     * provide a system clock using the UTC timezone.
     */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
