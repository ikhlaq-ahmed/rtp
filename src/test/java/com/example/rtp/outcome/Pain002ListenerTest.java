package com.example.rtp.outcome;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.example.rtp.infra.DeadLetters;
import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.testsupport.Pain002Xml;
import com.example.rtp.testsupport.RtpFixtures;
import jakarta.jms.TextMessage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** pain.002 over the queue (embedded Artemis standing in for IBM MQ, ADR-0005). */
@SpringBootTest
class Pain002ListenerTest {

    static final String QUEUE = "RTP.PAIN002.IN";

    @Autowired JmsTemplate jms;
    @Autowired JdbcClient jdbc;
    @MockitoSpyBean OutcomeService outcomes;
    @MockitoSpyBean DeadLetters deadLetters;

    @Test
    void aFailedL2CopyDoesNotRedeliverTheMessageOrOpenTheCaseAgain() throws Exception {
        String run = "L" + UUID.randomUUID().toString().substring(0, 8);
        org.mockito.Mockito.doThrow(new jakarta.jms.JMSRuntimeException("broker refused the copy"))
                .when(deadLetters).forward(org.mockito.ArgumentMatchers.eq(DeadLetters.Level.L2),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.contains(run));

        jms.convertAndSend(QUEUE, Pain002Xml.report(run + "-S1", run + "-MSG").groupStatus("BOGUS").xml());

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(cases(run + "-S1")).isEqualTo(1));
        Thread.sleep(1500); // a redelivery storm would show up within this time
        assertThat(cases(run + "-S1")).as("one case, no redelivery").isEqualTo(1);
        verify(outcomes, times(1)).receive(contains(run + "-S1"));
    }

    private int cases(String msgId) {
        return jdbc.sql("SELECT COUNT(*) FROM exception_case WHERE source_msg_id = :m").param("m", msgId)
                .query(Integer.class).single();
    }

    @Test
    void textMessageOnTheQueueIsApplied() {
        String instrId = sentPayment();

        jms.convertAndSend(QUEUE, settles(instrId));

        awaitSettled(instrId);
    }

    @Test
    void bytesMessageIsReadAsUtf8() {
        String instrId = sentPayment();

        jms.send(QUEUE, session -> {
            var m = session.createBytesMessage();
            m.writeBytes(settles(instrId).getBytes(StandardCharsets.UTF_8));
            return m;
        });

        awaitSettled(instrId);
    }

    @Test
    void transientFailureRollsTheMessageBackAndItIsRedelivered() {
        String instrId = sentPayment();
        doThrow(new TransientDataAccessResourceException("database blip"))
                .doCallRealMethod()
                .when(outcomes).receive(contains(instrId));

        jms.convertAndSend(QUEUE, settles(instrId));

        awaitSettled(instrId);
        verify(outcomes, atLeast(2)).receive(contains(instrId));
    }

    @Test
    void aMessageThatKeepsFailingMovesIntactToTheL1DeadLetterQueue() throws Exception {
        String instrId = sentPayment();
        doThrow(new TransientDataAccessResourceException("database down")).when(outcomes).receive(contains(instrId));

        jms.convertAndSend(QUEUE, settles(instrId), m -> {
            m.setStringProperty("testRun", instrId);
            return m;
        });

        jms.setReceiveTimeout(15_000);
        TextMessage dead = (TextMessage) jms.receiveSelected("RTP.PAIN002.DLQ.L1", "testRun = '" + instrId + "'");
        assertThat(dead).as("forwarded to L1").isNotNull();
        assertThat(dead.getText()).isEqualTo(settles(instrId));
        assertThat(dead.getStringProperty(DeadLetters.LEVEL)).isEqualTo("L1");
        assertThat(dead.getIntProperty(DeadLetters.DELIVERY_COUNT)).isEqualTo(5);
        assertThat(dead.getStringProperty(DeadLetters.REASON)).contains("database down");
        verify(outcomes, times(5)).receive(contains(instrId));
        assertThat(new RtpFixtures(jdbc).state(instrId)).isEqualTo(RtpState.of(IN_PAIN001));
    }

    @Test
    void aMessageThatCanNeverBeAppliedGoesToL2WithAnExceptionCase() throws Exception {
        String run = "L" + UUID.randomUUID().toString().substring(0, 8);
        String invalid = Pain002Xml.report(run + "-S1", run + "-MSG").groupStatus("BOGUS").xml();

        jms.convertAndSend(QUEUE, invalid, m -> {
            m.setStringProperty("testRun", run);
            return m;
        });

        jms.setReceiveTimeout(15_000);
        TextMessage dead = (TextMessage) jms.receiveSelected("RTP.PAIN002.DLQ.L2", "testRun = '" + run + "'");
        assertThat(dead).as("forwarded to L2").isNotNull();
        assertThat(dead.getStringProperty(DeadLetters.REASON)).contains("INVALID");
        verify(outcomes, times(1)).receive(contains(run + "-S1"));
        assertThat(jdbc.sql("SELECT case_type FROM exception_case WHERE source_msg_id = :m").param("m", run + "-S1")
                .query(String.class).list()).containsExactly("TERMINAL_ERROR");
    }

    private String sentPayment() {
        String run = "L" + UUID.randomUUID().toString().substring(0, 8);
        new RtpFixtures(jdbc).rtpInPayment(run + "-A", RtpState.of(IN_PAIN001), run + "-MSG", run + "-P1");
        return run + "-A";
    }

    private static String settles(String instrId) {
        String run = instrId.substring(0, instrId.length() - 2);
        return Pain002Xml.report(run + "-S1", run + "-MSG").pmtInf(run + "-P1").tx(instrId, "ACSC").done().xml();
    }

    private void awaitSettled(String instrId) {
        RtpFixtures fixtures = new RtpFixtures(jdbc);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(fixtures.state(instrId)).isEqualTo(RtpState.of(SETTLED)));
    }
}
