package com.example.rtp.inspect;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "rtp.ops.connection-test-enabled=true")
@AutoConfigureMockMvc
class ConnectionControllerTest {

    @Autowired MockMvc mvc;

    @Test
    void saysWhatTheServiceIsConnectedTo() throws Exception {
        mvc.perform(get("/api/ops/connections"))
                .andExpect(jsonPath("$.database.product").value(Matchers.startsWith("H2")))
                .andExpect(jsonPath("$.database.migrations").value("classpath:db/migration"))
                .andExpect(jsonPath("$.messaging.transport").value("Embedded Artemis"))
                .andExpect(jsonPath("$.messaging.queues.pain001").value("RTP.PAIN001.OUT"));
    }

    @Test
    void aFailedDatabaseTestExplainsItselfWithoutEchoingThePassword() throws Exception {
        mvc.perform(post("/api/ops/connections/test-database").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"vendor":"postgresql","host":"127.0.0.1","port":"1","name":"rtp","user":"u","password":"s3cret-pw"}"""))
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error").value(Matchers.not(Matchers.containsString("s3cret-pw"))))
                .andExpect(jsonPath("$.url").value(Matchers.startsWith("jdbc:postgresql://127.0.0.1:1/rtp")));
        mvc.perform(post("/api/ops/connections/test-database").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"vendor":"postgresql","host":"h","port":"5432","name":"rtp?x=y"}"""))
                .andExpect(jsonPath("$.ok").value(false));
    }
}
