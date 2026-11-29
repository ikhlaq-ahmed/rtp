package com.example.rtp.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileActOutboxTest {

    @TempDir Path root;

    @Test
    void writesOneFileNamedAfterTheMessageAndOverwritesOnResend() throws IOException {
        FileActOutbox outbox = new FileActOutbox(root);

        outbox.write("pain014", "MSG-1", "<a/>");
        outbox.write("pain014", "MSG-1", "<a/>");

        try (var files = Files.list(root.resolve("pain014"))) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactly("MSG-1.xml");
        }
        assertThat(Files.readString(root.resolve("pain014/MSG-1.xml"))).isEqualTo("<a/>");
    }

    @Test
    void unsafeNamesNeverEscapeTheChannelDirectory() throws IOException {
        FileActOutbox outbox = new FileActOutbox(root);

        Path written = outbox.write("pain014", "../../evil", "<a/>");

        assertThat(written.getParent()).isEqualTo(root.resolve("pain014"));
        assertThatThrownBy(() -> outbox.write("../x", "M", "<a/>")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void routesByDestination() {
        List<String> mq = new ArrayList<>();
        RoutingMessageSender sender = new RoutingMessageSender((d, p, h) -> mq.add(d), new FileActOutbox(root));

        sender.send("fileact:pain014", "<a/>", Map.of("rtpMessageId", "M-2"));
        sender.send("RTP.PAIN001.OUT", "<b/>", Map.of());

        assertThat(root.resolve("pain014/M-2.xml")).exists();
        assertThat(mq).containsExactly("RTP.PAIN001.OUT");
    }

    @Test
    void withoutAnOutboxDirectoryFileActSendsFailLoudly() {
        assertThatThrownBy(() -> new FileActOutbox(null).write("pain014", "M", "<a/>"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("rtp.fileact.outbox-dir");
    }
}
