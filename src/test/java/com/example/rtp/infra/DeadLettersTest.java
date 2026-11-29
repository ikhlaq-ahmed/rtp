package com.example.rtp.infra;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Found with the workbench: a STOMP client's 'destination-type' property made every L2 copy fail. */
class DeadLettersTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "rtpMessageId, true",
            "traceparent, true",
            "testRun, true",
            "destination-type, false", // set by STOMP clients; the JMS API refuses to set it
            "content-type, false",
            "1st, false",
            "JMSXDeliveryCount, false", // the broker's own
            "JMSCorrelationID, false"})
    void copiesOnlyPropertiesTheJmsApiCanSet(String name, boolean copyable) {
        assertThat(DeadLetters.copyable(name)).isEqualTo(copyable);
    }
}
