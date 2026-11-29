package com.example.rtp.infra;

import jakarta.jms.DeliveryMode;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.core.JmsTemplate;

/**
 * Default adapters. A JMS ConnectionFactory must exist: the IBM MQ one from the company framework in
 * production, embedded Artemis in tests. Without one the application does not start.
 */
@Configuration(proxyBeanMethods = false)
class InfraConfig {

    @Bean
    @ConditionalOnMissingBean
    FileActOutbox fileActOutbox(@Value("${rtp.fileact.outbox-dir:}") String outboxDir) {
        return new FileActOutbox(outboxDir.isBlank() ? null : Path.of(outboxDir));
    }

    @Bean
    @ConditionalOnMissingBean(MessageSender.class)
    MessageSender messageSender(JmsTemplate jmsTemplate, FileActOutbox fileActOutbox) {
        JmsTemplate persistent = new JmsTemplate(jmsTemplate.getConnectionFactory());
        persistent.setExplicitQosEnabled(true);
        persistent.setDeliveryMode(DeliveryMode.PERSISTENT);
        return new RoutingMessageSender(new JmsMessageSender(persistent), fileActOutbox);
    }
}
