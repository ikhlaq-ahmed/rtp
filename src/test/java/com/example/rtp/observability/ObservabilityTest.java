package com.example.rtp.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.testsupport.RtpFixtures;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** Metrics per state and the health endpoint (plan rule 11). */
@SpringBootTest
@AutoConfigureMockMvc
class ObservabilityTest {

    @Autowired StateGauges gauges;
    @Autowired MeterRegistry meters;
    @Autowired JdbcClient jdbc;
    @Autowired MockMvc mvc;

    @Test
    void gaugesFollowTheDatabase() {
        gauges.refresh();
        double before = meters.get("rtp.rtps").tag("status", "TIMED_OUT").gauge().value();

        new RtpFixtures(jdbc).rtp("OBS-" + UUID.randomUUID().toString().substring(0, 8),
                RtpState.timedOut(RtpStatus.IN_PAIN001));
        gauges.refresh();

        assertThat(meters.get("rtp.rtps").tag("status", "TIMED_OUT").gauge().value()).isEqualTo(before + 1);
        assertThat(meters.get("rtp.rtps").gauges()).hasSize(RtpStatus.values().length);
        assertThat(meters.find("rtp.exception_cases.open").gauges()).isNotEmpty();
        assertThat(meters.find("rtp.outbox.pending").gauge()).isNotNull();
    }

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }
}
