package com.example.rtp.ingest;

import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Turns the directory poller on only when an inbox directory is configured. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("rtp.fileact.inbox-dir")
class FileActConfig {

    @Bean
    FileActInbox fileActInbox(@Value("${rtp.fileact.inbox-dir}") Path inbox,
                              @Value("${rtp.fileact.archive-dir}") Path archive,
                              @Value("${rtp.fileact.glob:*.xml}") String glob) {
        return new DirectoryFileActInbox(inbox, archive, glob);
    }

    @Bean
    FileActPoller fileActPoller(FileActInbox inbox, IngestService ingest) {
        return new FileActPoller(inbox, ingest);
    }
}
