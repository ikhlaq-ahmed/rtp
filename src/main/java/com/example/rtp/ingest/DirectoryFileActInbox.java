package com.example.rtp.ingest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Directory-drop transport. The gateway must write each file under a non-matching name and rename it
 * when complete (e.g. {@code x.xml.part} to {@code x.xml}), so a half-written file is never picked up.
 *
 * <p>Each file is claimed before it is ingested: moved atomically into {@code archive/PROCESSING}. Finished
 * files move on to {@code archive/<STATUS>/<fileId>-<name>}. A file still in PROCESSING when the service starts
 * was taken by an earlier run that stopped (crash, kill, restart) and is returned as {@code recovered}: the
 * ingest resumes it, or just archives it if it had already finished, instead of calling it a duplicate.
 */
class DirectoryFileActInbox implements FileActInbox {

    static final String PROCESSING = "PROCESSING";

    private final Path inbox;
    private final Path archive;
    private final Path processing;
    private final String glob;

    DirectoryFileActInbox(Path inbox, Path archive, String glob) {
        this.inbox = inbox;
        this.archive = archive;
        this.processing = archive.resolve(PROCESSING);
        this.glob = glob;
    }

    @Override
    public List<Pending> pending() {
        List<Pending> out = new ArrayList<>();
        for (Path p : list(processing)) {
            out.add(new Pending(p, true));
        }
        for (Path p : list(inbox)) {
            out.add(new Pending(claim(p), false));
        }
        return out;
    }

    /** Matching regular files in name order; creates the directory if it is missing. */
    private List<Path> list(Path dir) {
        List<Path> files = new ArrayList<>();
        try {
            if (!Files.isDirectory(dir)) {
                Files.createDirectories(dir);
                return files; // nothing can have arrived in a directory that did not exist
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, glob)) {
                for (Path p : stream) {
                    if (Files.isRegularFile(p)) {
                        files.add(p);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read FileAct directory " + dir, e);
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return files;
    }

    private Path claim(Path file) {
        try {
            return Files.move(file, processing.resolve(file.getFileName()), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot claim FileAct file " + file, e);
        }
    }

    @Override
    public void complete(Path file, IngestOutcome outcome) {
        if (!outcome.status().isComplete()) {
            return; // stays in PROCESSING and is resumed on the next poll
        }
        try {
            Path target = Files.createDirectories(archive.resolve(outcome.status().name()))
                    .resolve(outcome.fileId() + "-" + file.getFileName());
            Files.move(file, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
