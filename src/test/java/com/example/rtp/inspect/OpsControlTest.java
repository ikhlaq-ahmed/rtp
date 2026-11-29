package com.example.rtp.inspect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.rtp.ingest.IngestService;
import com.example.rtp.testsupport.Pain013Xml;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;

/** Pausing scheduled jobs, the event-driven switches, and the local data reset. */
@SpringBootTest(properties = {"rtp.ops.enabled=true", "rtp.ops.reset-enabled=true", "rtp.scheduling.enabled=true",
        "rtp.payment.auto=false"})
@AutoConfigureMockMvc
@DirtiesContext // scheduled jobs run in this context: close it so they never touch later test classes
class OpsControlTest {

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(Instant.parse("2026-11-28T09:00:00Z"), ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @Autowired MockMvc mvc;
    @Autowired IngestService ingest;
    @Autowired JdbcClient jdbc;

    @Test
    void scheduledJobsCanBePausedAndResumed() throws Exception {
        mvc.perform(get("/api/ops/schedules"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[*].id", hasItem("DeltaReporter.scheduled")))
                .andExpect(jsonPath("$.jobs[?(@.id == 'DeltaReporter.scheduled')].enabled").value(hasItem(true)))
                .andExpect(jsonPath("$.resetEnabled").value(true));

        mvc.perform(put("/api/ops/schedules/{id}", "DeltaReporter.scheduled").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.nextRun").doesNotExist());
        mvc.perform(put("/api/ops/schedules/{id}", "DeltaReporter.scheduled").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.nextRun").exists());
        mvc.perform(put("/api/ops/schedules/{id}", "No.such").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(status().isNotFound());
    }

    @Test
    void withDecideOnLoadOffALoadedFileWaitsForTheSweeper() throws Exception {
        mvc.perform(put("/api/ops/switches/{n}", "decide-on-load").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(jsonPath("$['decide-on-load']").value(false));
        try {
            long fileId = ingestFile(3);
            assertThat(jdbc.sql("""
                            SELECT COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                            WHERE d.inbound_file_id = :f AND r.current_status = 'RECEIVED'""")
                    .param("f", fileId).query(Integer.class).single()).isEqualTo(3);
        } finally {
            mvc.perform(put("/api/ops/switches/{n}", "decide-on-load").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":true}"));
        }
        mvc.perform(put("/api/ops/switches/{n}", "no-such").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(status().isNotFound());
    }

    @Test
    void resetEmptiesTheDatabaseAndKeepsTheSchedulesAsTheyWere() throws Exception {
        ingestFile(2);
        // A duplicate pointing back at its original (inbound_file references itself): the reset must handle it.
        Path same = dir.resolve("same.xml");
        Files.writeString(same, Pain013Xml.document("OPS-DUP-" + UUID.randomUUID().toString().substring(0, 8)).withTransactions(1).xml());
        ingest.ingest(same);
        ingest.ingest(same);
        mvc.perform(put("/api/ops/schedules/{id}", "TimeoutSweeper.scheduled").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"));

        mvc.perform(post("/api/ops/reset")).andExpect(status().isOk()).andExpect(jsonPath("$.deleted.rtp").exists());

        for (String table : DataReset.TABLES) {
            assertThat(jdbc.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single()).as(table).isZero();
        }
        mvc.perform(get("/api/ops/schedules"))
                .andExpect(jsonPath("$.jobs[?(@.id == 'TimeoutSweeper.scheduled')].enabled").value(hasItem(false)))
                .andExpect(jsonPath("$.jobs[?(@.id == 'DeltaReporter.scheduled')].enabled").value(hasItem(true)));
        mvc.perform(put("/api/ops/schedules/{id}", "TimeoutSweeper.scheduled").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"));
        assertThat(ingestFile(2)).as("ingest works after a reset").isPositive();
    }

    private long ingestFile(int rtps) throws Exception {
        Path file = dir.resolve("ops-" + System.nanoTime() + ".xml");
        Files.writeString(file, Pain013Xml.document("OPS-" + UUID.randomUUID().toString().substring(0, 8)).withTransactions(rtps).xml());
        return ingest.ingest(file).fileId();
    }
}
