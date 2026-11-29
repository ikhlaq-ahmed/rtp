package com.example.rtp.inspect;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.rtp.ingest.IngestService;
import com.example.rtp.outcome.OutcomeService;
import com.example.rtp.testsupport.Pain002Xml;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;

/** The read-only inspection API and the ops API the workbench drives. */
@SpringBootTest(properties = {"rtp.inspect.enabled=true", "rtp.ops.enabled=true"})
@AutoConfigureMockMvc
class InspectControllerTest {

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(Instant.parse("2026-11-28T09:00:00Z"), ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @Autowired MockMvc mvc;
    @Autowired IngestService ingest;
    @Autowired OutcomeService outcomes;
    @Autowired JdbcClient jdbc;

    @Test
    void everyStepOfOneRtpCanBeInspected() throws Exception {
        String msgId = "INS-" + UUID.randomUUID().toString().substring(0, 8);
        Path file = dir.resolve(msgId + ".xml");
        Files.writeString(file, Pain013Xml.document(msgId).withTransactions(2).xml());
        long fileId = ingest.ingest(file).fileId();
        String instrId = jdbc.sql("SELECT instr_id FROM rtp WHERE end_to_end_id = :e").param("e", msgId + "-1")
                .query(String.class).single();
        String pain001 = jdbc.sql("SELECT pain001_msg_id FROM rtp WHERE instr_id = :i").param("i", instrId)
                .query(String.class).single();
        outcomes.receive(Pain002Xml.report(msgId + "-S1", pain001).groupStatus("ACSC").xml());
        mvc.perform(post("/api/ops/report")).andExpect(status().isOk()).andExpect(jsonPath("$.job").value("report"));

        mvc.perform(get("/api/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rtpsByStatus.SETTLED").value(greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.outbox.pending").exists());
        mvc.perform(get("/api/files"))
                .andExpect(jsonPath("$[*].id", hasItem((int) fileId)));
        mvc.perform(get("/api/files/{id}", fileId))
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.documents[0].msgId").value(msgId))
                .andExpect(jsonPath("$.rtpsByStatus.SETTLED").value(2))
                .andExpect(jsonPath("$.pain001s[0].msgId").value(pain001))
                .andExpect(jsonPath("$.statusReports[0].nbOfItems").value(2))
                .andExpect(jsonPath("$.reconciliation.complete").value(true))
                .andExpect(jsonPath("$.ingestRuns.length()").value(1))
                .andExpect(jsonPath("$.ingestRuns[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.ingestRuns[0].writeCount").value(2));
        mvc.perform(get("/api/files"))
                .andExpect(jsonPath("$[?(@.id == " + fileId + ")].ingestRuns").value(org.hamcrest.Matchers.contains(1)))
                // a boolean on every database (PostgreSQL and MySQL store the flag as 0/1)
                .andExpect(jsonPath("$[?(@.id == " + fileId + ")].reconciled").value(org.hamcrest.Matchers.contains(true)));
        mvc.perform(get("/api/files/{id}/progress", fileId))
                .andExpect(jsonPath("$.declared").value(2))
                .andExpect(jsonPath("$.rtpsByStatus.SETTLED").value(2))
                .andExpect(jsonPath("$.reported.SETTLED").value(2))
                .andExpect(jsonPath("$.pain001.files").value(1))
                .andExpect(jsonPath("$.pain002").value(1))
                .andExpect(jsonPath("$.statusReports").value(1))
                .andExpect(jsonPath("$.loading.status").value("COMPLETED"))
                .andExpect(jsonPath("$.loading.writeCount").value(2));
        mvc.perform(get("/api/db/schema"))
                .andExpect(jsonPath("$.tables[?(@.name =~ /(?i)rtp/)].primaryKey[0]").value(org.hamcrest.Matchers.hasItem(
                        org.hamcrest.Matchers.equalToIgnoringCase("instr_id"))))
                .andExpect(jsonPath("$.tables[?(@.name =~ /(?i)status_history/)].foreignKeys[0].refTable").value(
                        org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.equalToIgnoringCase("rtp"))));
        mvc.perform(get("/api/db/queries").param("sort", "count"))
                .andExpect(jsonPath("$.queries[0].count").value(org.hamcrest.Matchers.greaterThan(0)));
        mvc.perform(get("/api/reconciliations").param("state", "complete"))
                .andExpect(jsonPath("$[?(@.fileId == " + fileId + ")].settledCount").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath("$[?(@.fileId == " + fileId + ")].declaredCount").value(org.hamcrest.Matchers.contains(2)));
        mvc.perform(get("/api/db/pool")).andExpect(jsonPath("$.max").value(org.hamcrest.Matchers.greaterThan(0)));
        mvc.perform(get("/api/db/contention")).andExpect(jsonPath("$.deadlock").exists());
        mvc.perform(get("/api/db/batch").param("limit", "5"))
                .andExpect(jsonPath("$[0].jobName").value("pain013IngestJob"));
        mvc.perform(get("/api/files/{id}/rtps", fileId).param("status", "SETTLED"))
                .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/rtps/{id}", instrId))
                .andExpect(jsonPath("$.endToEndId").value(msgId + "-1"))
                .andExpect(jsonPath("$.history[*].toStatus").value(org.hamcrest.Matchers.contains(
                        "RECEIVED", "RTP_ACCEPTED", "IN_PAIN001", "SETTLED")))
                .andExpect(jsonPath("$.paymentOutcomes[0].result").value("APPLIED"))
                .andExpect(jsonPath("$.statusReportItems[0].reportedCode").value("ACSC"));
        mvc.perform(get("/api/search").param("q", msgId + "-1"))
                .andExpect(jsonPath("$[0].kind").value("RTP"))
                .andExpect(jsonPath("$[0].id").value(instrId));
        mvc.perform(get("/api/messages/PAIN001/{k}", pain001))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<MsgId>" + pain001 + "</MsgId>")));
        mvc.perform(get("/api/pain002/{m}", msgId + "-S1"))
                .andExpect(jsonPath("$.result").value("APPLIED"))
                // one Payment Outcome per Payment in that pain.001 (other tests' leftover RTPs can share it)
                .andExpect(jsonPath("$.items.length()").value(jdbc.sql("SELECT COUNT(*) FROM rtp WHERE pain001_msg_id = :p")
                        .param("p", pain001).query(Integer.class).single()));
    }

    @Test
    void unknownThingsAre404AndBadInputIs400() throws Exception {
        mvc.perform(get("/api/rtps/{id}", "NO-SUCH-RTP")).andExpect(status().isNotFound());
        mvc.perform(get("/api/files/{id}", 987_654_321L)).andExpect(status().isNotFound());
        mvc.perform(post("/api/ops/no-such-job")).andExpect(status().isNotFound());
        mvc.perform(post("/api/ops/reset")).andExpect(status().isForbidden()); // reset is off unless rtp.ops.reset-enabled
        mvc.perform(get("/api/search").param("q", "ab")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/messages/PAIN999/x")).andExpect(status().isBadRequest());
    }
}
