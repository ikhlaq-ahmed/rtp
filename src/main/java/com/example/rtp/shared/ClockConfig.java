package com.example.rtp.shared;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ClockConfig {

    /** UTC everywhere; tests replace this with a fixed clock. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
