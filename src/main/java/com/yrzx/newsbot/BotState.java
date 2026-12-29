package com.yrzx.newsbot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

public final class BotState {
    private static final String LAST_NEWS_ID = "lastNewsId";
    private static final String SELECTED_CHANNEL_ID = "selectedChannelId";
    private final Path stateFile;

    public BotState(Path stateFile) {
        this.stateFile = stateFile;
    }

    public synchronized String lastNewsId() throws IOException {
        return load().getProperty(LAST_NEWS_ID, "");
    }

    public synchronized String channelId(String envFallback) throws IOException {
        String saved = load().getProperty(SELECTED_CHANNEL_ID, "").trim();
        return saved.isBlank() ? envFallback : saved;
    }

    public synchronized void setChannelId(String channelId) throws IOException {
        Properties state = load();
        state.setProperty(SELECTED_CHANNEL_ID, channelId);
        save(state);
    }

    public synchronized void setLastNewsId(String newsId) throws IOException {
        Properties state = load();
        state.setProperty(LAST_NEWS_ID, newsId);
        save(state);
    }

    private Properties load() throws IOException {
        Properties state = new Properties();
        if (Files.exists(stateFile)) {
            try (var input = Files.newInputStream(stateFile)) {
                state.load(input);
            }
        }
        return state;
    }

    private void save(Properties state) throws IOException {
        Path parent = stateFile.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
        try (var output = Files.newOutputStream(temp)) {
            state.store(output, "Yiren Zhixia news bot state");
        }
        try {
            Files.move(temp, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            Files.move(temp, stateFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
