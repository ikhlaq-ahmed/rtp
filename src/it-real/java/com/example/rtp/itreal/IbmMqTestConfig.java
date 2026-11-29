package com.example.rtp.itreal;

import com.ibm.mq.jakarta.jms.MQConnectionFactory;
import com.ibm.msg.client.jakarta.wmq.WMQConstants;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Stands in for the company framework's IBM MQ ConnectionFactory (ADR-0006). Defining it makes the embedded
 * Artemis auto-configuration back off.
 */
@TestConfiguration(proxyBeanMethods = false)
class IbmMqTestConfig {

    @Bean
    ConnectionFactory ibmMqConnectionFactory(@Value("${rtp.it.mq.host}") String host,
                                             @Value("${rtp.it.mq.port}") int port,
                                             @Value("${rtp.it.mq.queue-manager}") String queueManager,
                                             @Value("${rtp.it.mq.channel}") String channel,
                                             @Value("${rtp.it.mq.user}") String user,
                                             @Value("${rtp.it.mq.password}") String password) throws JMSException {
        MQConnectionFactory cf = new MQConnectionFactory();
        cf.setHostName(host);
        cf.setPort(port);
        cf.setQueueManager(queueManager);
        cf.setChannel(channel);
        cf.setTransportType(WMQConstants.WMQ_CM_CLIENT);
        if (!user.isBlank()) {
            cf.setStringProperty(WMQConstants.USERID, user);
            cf.setStringProperty(WMQConstants.PASSWORD, password);
            cf.setBooleanProperty(WMQConstants.USER_AUTHENTICATION_MQCSP, true);
        }
        return cf;
    }
}
