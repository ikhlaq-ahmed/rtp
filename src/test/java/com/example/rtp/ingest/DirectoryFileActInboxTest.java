package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DirectoryFileActInboxTest {

    @TempDir Path root;

    @Test
    void aMissingInboxIsCreatedInsteadOfFailingEveryPoll() {
        Path inbox = root.resolve("not/yet/there");
        DirectoryFileActInbox box = new DirectoryFileActInbox(inbox, root.resolve("archive"), "*.xml");

        assertThat(box.pending()).isEmpty();
        assertThat(inbox).isDirectory();
    }

    @Test
    void claimsOnlyMatchingFilesInNameOrder() throws IOException {
        Path inbox = Files.createDirectories(root.resolve("in"));
        Files.writeString(inbox.resolve("b.xml"), "x");
        Files.writeString(inbox.resolve("a.xml"), "x");
        Files.writeString(inbox.resolve("c.xml.part"), "still being written");

        List<FileActInbox.Pending> pending = new DirectoryFileActInbox(inbox, root.resolve("archive"), "*.xml").pending();

        assertThat(pending).extracting(p -> p.path().getFileName().toString()).containsExactly("a.xml", "b.xml");
        assertThat(pending).allSatisfy(p -> {
            assertThat(p.recovered()).isFalse();
            assertThat(p.path().getParent()).isEqualTo(root.resolve("archive/PROCESSING"));
        });
        assertThat(inbox.resolve("a.xml")).as("claimed: no longer in the inbox").doesNotExist();
        assertThat(inbox.resolve("c.xml.part")).exists();
    }

    @Test
    void aFileLeftInProcessingByAnEarlierRunComesBackFirstAsRecovered() throws IOException {
        Path inbox = Files.createDirectories(root.resolve("in"));
        Files.writeString(inbox.resolve("new.xml"), "x");
        Path processing = Files.createDirectories(root.resolve("archive/PROCESSING"));
        Files.writeString(processing.resolve("crashed.xml"), "x");

        List<FileActInbox.Pending> pending = new DirectoryFileActInbox(inbox, root.resolve("archive"), "*.xml").pending();

        assertThat(pending).extracting(p -> p.path().getFileName() + " " + p.recovered())
                .containsExactly("crashed.xml true", "new.xml false");
    }

    @Test
    void completedFilesAreArchivedByOutcomeAndNamedByFileId() throws IOException {
        Path inbox = Files.createDirectories(root.resolve("in"));
        Files.writeString(inbox.resolve("a.xml"), "x");
        DirectoryFileActInbox box = new DirectoryFileActInbox(inbox, root.resolve("archive"), "*.xml");
        Path claimed = box.pending().getFirst().path();

        box.complete(claimed, new IngestOutcome(42, InboundFileStatus.REJECTED_DUPLICATE));

        assertThat(claimed).doesNotExist();
        assertThat(root.resolve("archive/REJECTED_DUPLICATE/42-a.xml")).exists();
    }

    @Test
    void incompleteFilesStayClaimedAndAreResumedOnTheNextPoll() throws IOException {
        Path inbox = Files.createDirectories(root.resolve("in"));
        Files.writeString(inbox.resolve("a.xml"), "x");
        DirectoryFileActInbox box = new DirectoryFileActInbox(inbox, root.resolve("archive"), "*.xml");
        Path claimed = box.pending().getFirst().path();

        box.complete(claimed, new IngestOutcome(7, InboundFileStatus.RECEIVED));

        assertThat(claimed).exists();
        assertThat(box.pending()).singleElement().satisfies(p -> assertThat(p.recovered()).isTrue());
    }
}
