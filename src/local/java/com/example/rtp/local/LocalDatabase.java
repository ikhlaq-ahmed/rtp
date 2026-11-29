package com.example.rtp.local;

import com.example.rtp.shared.DatabaseUrls;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/**
 * Local runs only: reads ./.env, which the workbench's Control tab writes, and turns it into Spring settings.
 * <ul>
 *   <li>RTP_DB_VENDOR, _HOST, _PORT, _NAME, _USER, _PASSWORD, _POOL_SIZE: the database. h2, or no .env, keeps the
 *       H2 file named in application-local.properties. Flyway follows the URL (SqlDialect).</li>
 *   <li>RTP_MQ_HOST, _PORT, _QUEUE_MANAGER, _CHANNEL, _USER, _PASSWORD: IBM MQ, used only when the service is built
 *       with -Pibmmq (RTP_MQ_TRANSPORT=ibmmq; the workbench adds the profile). RTP_MQ_PAIN001_QUEUE, _PAIN002_QUEUE,
 *       _DLQ_L1, _DLQ_L2: queue names, used with either broker.</li>
 * </ul>
 * Environment variables and -D options with the same names win over the file.
 */
class LocalDatabase implements EnvironmentPostProcessor {

    private static final Map<String, String> MQ = Map.of(
            "RTP_MQ_HOST", "rtp.mq.host",
            "RTP_MQ_PORT", "rtp.mq.port",
            "RTP_MQ_QUEUE_MANAGER", "rtp.mq.queue-manager",
            "RTP_MQ_CHANNEL", "rtp.mq.channel",
            "RTP_MQ_USER", "rtp.mq.user",
            "RTP_MQ_PASSWORD", "rtp.mq.password",
            "RTP_MQ_PAIN001_QUEUE", "rtp.payment.queue",
            "RTP_MQ_PAIN002_QUEUE", "rtp.outcome.queue",
            "RTP_MQ_DLQ_L1", "rtp.outcome.dlq-l1",
            "RTP_MQ_DLQ_L2", "rtp.outcome.dlq-l2");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        // Only for the local profile. Classes from a -Plocal build can linger in target/ during a plain test run,
        // and tests must never pick up the developer's real database from .env.
        if (!java.util.Arrays.asList(env.getActiveProfiles()).contains("local")) {
            return;
        }
        Map<String, String> v = read(Path.of(env.getProperty("rtp.local.env-file", ".env")));
        env.getSystemEnvironment().forEach((k, val) -> { if (k.startsWith("RTP_DB_") || k.startsWith("RTP_MQ_")) v.put(k, String.valueOf(val)); });
        System.getProperties().forEach((k, val) -> {
            String key = k.toString();
            if (key.startsWith("RTP_DB_") || key.startsWith("RTP_MQ_")) v.put(key, val.toString());
        });
        Map<String, Object> props = new HashMap<>();
        MQ.forEach((key, prop) -> { String val = v.get(key); if (val != null && !val.isBlank()) props.put(prop, val.trim()); });

        String vendor = v.getOrDefault("RTP_DB_VENDOR", "h2").trim().toLowerCase(Locale.ROOT);
        props.put("rtp.local.db-vendor", vendor.isEmpty() ? "h2" : vendor);
        if (!vendor.isEmpty() && !vendor.equals("h2")) {
            props.put("spring.datasource.url", DatabaseUrls.of(vendor, v.get("RTP_DB_HOST"), v.get("RTP_DB_PORT"), v.get("RTP_DB_NAME")));
            props.put("spring.datasource.username", v.getOrDefault("RTP_DB_USER", ""));
            props.put("spring.datasource.password", v.getOrDefault("RTP_DB_PASSWORD", ""));
            props.put("spring.datasource.hikari.maximum-pool-size", v.getOrDefault("RTP_DB_POOL_SIZE", "10"));
        }
        // Above the config files (which name the H2 URL and the default queues), below real environment variables
        // and -D options.
        env.getPropertySources().addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new MapPropertySource("localSettings(.env)", props));
    }

    private static Map<String, String> read(Path file) {
        Map<String, String> out = new HashMap<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + file.toAbsolutePath(), e);
        }
        p.forEach((k, val) -> out.put(k.toString().trim(), unquote(val.toString().trim())));
        return out;
    }

    private static String unquote(String s) {
        return s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))
                ? s.substring(1, s.length() - 1) : s;
    }
}
