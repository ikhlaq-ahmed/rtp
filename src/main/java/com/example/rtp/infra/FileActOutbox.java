package com.example.rtp.infra;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The FileAct "out" side as a directory drop (docs/plan.md "Transport"): each message becomes one file, written
 * to a temporary name and moved into place atomically, so the FileAct agent never picks up half a file.
 * The company's FileAct adapter can replace this without touching the domain.
 */
public class FileActOutbox {

    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]{1,100}");

    private final Path root;

    public FileActOutbox(Path root) {
        this.root = root;
    }

    /**
     * @param channel  sub-directory under the outbox root, e.g. {@code pain014}
     * @param fileName base name without extension, usually the message's MsgId; re-sending the same message
     *                 overwrites the same file (receivers dedupe on MsgId, ADR-0009)
     */
    public Path write(String channel, String fileName, String payload) {
        if (root == null) {
            throw new IllegalStateException("rtp.fileact.outbox-dir is not set; cannot write to FileAct channel " + channel);
        }
        String name = fileName != null && SAFE.matcher(fileName).matches() ? fileName : UUID.randomUUID().toString();
        if (!SAFE.matcher(channel).matches()) {
            throw new IllegalArgumentException("Bad FileAct channel name: " + channel);
        }
        try {
            Path dir = Files.createDirectories(root.resolve(channel));
            Path tmp = Files.createTempFile(dir, "." + name, ".part");
            Files.writeString(tmp, payload, StandardCharsets.UTF_8);
            return Files.move(tmp, dir.resolve(name + ".xml"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write FileAct file " + name + " to " + root.resolve(channel), e);
        }
    }
}
