package com.example.rtp.payment;

import com.example.rtp.shared.Ids;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentProperties.class)
class PaymentConfig {

    @Bean
    Pain001Planner pain001Planner(PaymentProperties props) {
        return new Pain001Planner(props.maxTxsPerFile(), Ids::newId);
    }

    @Bean
    Pain001Writer pain001Writer(PaymentProperties props) {
        return new Pain001Writer(props.initiatingPartyName(), props.debtorAgentBic());
    }
}
