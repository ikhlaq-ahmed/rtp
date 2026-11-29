package com.example.rtp.local;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.artemis.autoconfigure.ArtemisConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Local runs only (Maven profile "local"): opens a STOMP port on the embedded Artemis broker, so the workbench's
 * simulated Payment App can read pain.001 from RTP.PAIN001.OUT and put pain.002 on RTP.PAIN002.IN. The service
 * itself still talks JMS in-VM, exactly as it would to IBM MQ.
 */
@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalBrokerConfig {

    @Bean
    ArtemisConfigurationCustomizer stompAcceptor(@Value("${rtp.local.stomp-port:61613}") int port) {
        return configuration -> {
            try {
                configuration.addAcceptorConfiguration("stomp",
                        "tcp://127.0.0.1:" + port + "?protocols=STOMP;anycastPrefix=/queue/");
            } catch (Exception e) {
                throw new IllegalStateException("Cannot open the local STOMP acceptor on port " + port, e);
            }
        };
    }
}
