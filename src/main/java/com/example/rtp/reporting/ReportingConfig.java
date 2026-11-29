package com.example.rtp.reporting;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReportingProperties.class)
class ReportingConfig {

    @Bean
    Pain014Writer pain014Writer(ReportingProperties props) {
        return new Pain014Writer(props.initiatingPartyName(), props.initiatingPartyBic());
    }
}
