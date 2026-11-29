package com.example.rtp.outcome;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OutcomeConfig {

    @Bean
    Pain002Reader pain002Reader() {
        return new Pain002Reader();
    }

    @Bean
    OutcomeResolver outcomeResolver() {
        return new OutcomeResolver();
    }
}
