package com.example.rtp.ibmmq;

import jakarta.jms.Connection;
import jakarta.jms.JMSException;
import jakarta.jms.Queue;
import jakarta.jms.QueueBrowser;
import jakarta.jms.Session;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tests IBM MQ settings before the service switches to them: connects to the queue manager and opens a browser on
 * each queue (read-only, nothing is consumed). Only in -Pibmmq builds, only with rtp.ops.connection-test-enabled.
 */
@RestController
@ConditionalOnProperty(name = "rtp.ops.connection-test-enabled", havingValue = "true")
class IbmMqTestController {

    record MqTest(String host, Integer port, String queueManager, String channel, String user, String password,
                  String cipherSuite, List<String> queues) {
    }

    @PostMapping("/api/ops/connections/test-mq")
    Map<String, Object> test(@RequestBody MqTest t) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> queues = new LinkedHashMap<>();
        try (Connection c = IbmMqConfig.factory(t.host(), t.port() == null ? 1414 : t.port(), t.queueManager(), t.channel(),
                t.user(), t.password(), t.cipherSuite()).createConnection()) {
            out.put("ok", true);
            out.put("provider", c.getMetaData().getJMSProviderName() + " " + c.getMetaData().getProviderVersion());
            try (Session s = c.createSession(false, Session.AUTO_ACKNOWLEDGE)) {
                for (String name : t.queues() == null ? List.<String>of() : t.queues()) {
                    try {
                        Queue q = s.createQueue("queue:///" + name);
                        try (QueueBrowser b = s.createBrowser(q)) {
                            b.getEnumeration().hasMoreElements();
                            queues.put(name, "ok");
                        }
                    } catch (JMSException e) {
                        queues.put(name, reason(e));
                        out.put("ok", false);
                    }
                }
            }
        } catch (JMSException e) {
            out.put("ok", false);
            out.put("error", reason(e) + hint(e));
        }
        out.put("queues", queues);
        return out;
    }

    private static String reason(JMSException e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return e.getMessage() + (root != e ? " (" + root.getMessage() + ")" : "");
    }

    private static String hint(JMSException e) {
        String m = String.valueOf(e.getMessage()) + e.getErrorCode();
        if (m.contains("2035")) {
            return " MQRC 2035 NOT_AUTHORIZED: check the user, password and the channel's authentication records.";
        }
        if (m.contains("2059") || m.contains("2538")) {
            return " The queue manager is not reachable: check the host, port and that its listener is running.";
        }
        if (m.contains("2540")) {
            return " Unknown channel name.";
        }
        return "";
    }
}
