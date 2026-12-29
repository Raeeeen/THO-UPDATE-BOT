package com.yrzx.newsbot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

public final class BotState {
    private static final String LAST_NEWS_ID = "lastNewsId";
    private static final String LEGACY_SELECTED_CHANNEL_ID = "selectedChannelId";
    private static final String SELECTED_CHANNEL_PREFIX = "selectedChannelId.";
    private final Path stateFile;

    public BotState(Path stateFile) {
        this.stateFile = stateFile;
    }

    public synchronized String lastNewsId() throws IOException {
        return load().getProperty(LAST_NEWS_ID, "");
    }

    public synchronized Map<String, String> channelIds() throws IOException {
        Properties state = load();
        Map<String, String> channels = new LinkedHashMap<>();
        for (String key : state.stringPropertyNames()) {
            if (key.startsWith(SELECTED_CHANNEL_PREFIX)) {
                String guildId = key.substring(SELECTED_CHANNEL_PREFIX.length()).trim();
                String channelId = state.getProperty(key, "").trim();
                if (!guildId.isBlank() && !channelId.isBlank()) channels.put(guildId, channelId);
            }
        }
        return Map.copyOf(channels);
    }

    public synchronized String legacyChannelId() throws IOException {
        return load().getProperty(LEGACY_SELECTED_CHANNEL_ID, "").trim();
    }

    public synchronized void setChannelId(String guildId, String channelId) throws IOException {
        if (guildId == null || guildId.isBlank()) throw new IllegalArgumentException("Guild ID is required.");
        Properties state = load();
        state.setProperty(SELECTED_CHANNEL_PREFIX + guildId, channelId);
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
