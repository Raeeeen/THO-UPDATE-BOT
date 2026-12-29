package com.yrzx.newsbot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class LastSeenState {
    private final Path file;

    public LastSeenState(Path file) {
        this.file = file;
    }

    public synchronized String read() throws IOException {
        if (!Files.exists(file)) return "";
        return Files.readString(file, StandardCharsets.UTF_8).strip();
    }

    public synchronized void markSeen(String value) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);

        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, value, StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
