package com.example.rtp.lifecycle;

import com.example.rtp.shared.BusinessCalendar;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SlaProperties.class)
public class LifecycleConfig {

    @Bean
    @ConditionalOnMissingBean
    BusinessCalendar businessCalendar() {
        return new BusinessCalendar();
    }

    @Bean
    SlaPolicy slaPolicy(SlaProperties props, BusinessCalendar calendar) {
        return new SlaPolicy(props.rtpAccepted(), props.inPain001(), props.businessZone(), calendar);
    }
}
