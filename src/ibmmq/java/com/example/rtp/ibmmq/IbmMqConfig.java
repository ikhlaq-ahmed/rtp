package com.example.rtp.ibmmq;

import com.ibm.mq.jakarta.jms.MQConnectionFactory;
import com.ibm.msg.client.jakarta.wmq.WMQConstants;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Built only with -Pibmmq: an IBM MQ client connection from rtp.mq.* (the workbench's Control tab writes them to
 * .env as RTP_MQ_*). Defining a ConnectionFactory makes the embedded Artemis back off. In production the company
 * framework provides this bean instead (ADR-0006), so this class never ships.
 */
@Configuration(proxyBeanMethods = false)
public class IbmMqConfig {

    @Bean
    ConnectionFactory ibmMqConnectionFactory(@Value("${rtp.mq.host:localhost}") String host,
                                             @Value("${rtp.mq.port:1414}") int port,
                                             @Value("${rtp.mq.queue-manager:QM1}") String queueManager,
                                             @Value("${rtp.mq.channel:DEV.APP.SVRCONN}") String channel,
                                             @Value("${rtp.mq.user:}") String user,
                                             @Value("${rtp.mq.password:}") String password,
                                             @Value("${rtp.mq.cipher-suite:}") String cipherSuite) throws JMSException {
        return factory(host, port, queueManager, channel, user, password, cipherSuite);
    }

    static MQConnectionFactory factory(String host, int port, String queueManager, String channel, String user,
                                       String password, String cipherSuite) throws JMSException {
        MQConnectionFactory cf = new MQConnectionFactory();
        cf.setHostName(host);
        cf.setPort(port);
        cf.setQueueManager(queueManager);
        cf.setChannel(channel);
        cf.setTransportType(WMQConstants.WMQ_CM_CLIENT);
        if (cipherSuite != null && !cipherSuite.isBlank()) {
            cf.setSSLCipherSuite(cipherSuite);
        }
        if (user != null && !user.isBlank()) {
            cf.setStringProperty(WMQConstants.USERID, user);
            cf.setStringProperty(WMQConstants.PASSWORD, password == null ? "" : password);
            cf.setBooleanProperty(WMQConstants.USER_AUTHENTICATION_MQCSP, true);
        }
        return cf;
    }
}
