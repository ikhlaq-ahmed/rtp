package com.example.rtp.exception;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
class ExceptionCaseControllerTest {

    @Autowired MockMvc mvc;
    @Autowired ExceptionCases cases;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;

    @Test
    void listsOpenCasesOfOneTypeNewestFirst() throws Exception {
        String src = open(ExceptionCaseType.UNMATCHED_PAIN002);

        mvc.perform(get("/exceptions").param("type", "UNMATCHED_PAIN002"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].sourceMsgId", hasItem(src)))
                .andExpect(jsonPath("$[*].type", not(hasItem("TERMINAL_ERROR"))));
        mvc.perform(get("/exceptions").param("type", "UNMATCHED_PAIN002").param("status", "CLOSED"))
                .andExpect(jsonPath("$[*].sourceMsgId", not(hasItem(src))));
    }

    @Test
    void closingByHandRecordsTheResolutionOnce() throws Exception {
        String src = open(ExceptionCaseType.TERMINAL_ERROR);
        long id = jdbc.sql("SELECT id FROM exception_case WHERE source_msg_id = :s").param("s", src)
                .query(Long.class).single();

        mvc.perform(post("/exceptions/{id}/close", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolution\":\"Resent by operations\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolution").value("Resent by operations"))
                .andExpect(jsonPath("$.closedAt").isNotEmpty());
        mvc.perform(post("/exceptions/{id}/close", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolution\":\"again\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.resolution").value("Resent by operations"));
        mvc.perform(get("/exceptions/{id}", id))
                .andExpect(jsonPath("$.resolution").value("Resent by operations"));
    }

    @Test
    void rejectsBadRequests() throws Exception {
        mvc.perform(post("/exceptions/{id}/close", 987_654_321L).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\"x\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/exceptions/{id}/close", 1L).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(get("/exceptions").param("limit", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/exceptions").param("type", "NO_SUCH_TYPE")).andExpect(status().isBadRequest());
    }

    private String open(ExceptionCaseType type) {
        String src = "EXC-" + UUID.randomUUID().toString().substring(0, 8);
        tx.executeWithoutResult(s -> cases.openForMessage(type, src, "test case"));
        return src;
    }
}
