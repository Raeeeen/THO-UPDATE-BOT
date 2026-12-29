package com.yrzx.newsbot;

import io.github.cdimascio.dotenv.Dotenv;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        boolean once = Arrays.asList(args).contains("--once");
        Dotenv env = Dotenv.configure().ignoreIfMissing().load();
        String token = required(env, "DISCORD_BOT_TOKEN");
        String channelId = envValue(env, "DISCORD_CHANNEL_ID", "").trim();
        String geminiKey = required(env, "GEMINI_API_KEY");
        String modelList = envValue(env, "GEMINI_MODELS",
                envValue(env, "GEMINI_MODEL", "gemini-helium,gemini-4-hydrogen,gemini-3.5-flash-lite"));
        String language = envValue(env, "NEWS_TARGET_LANGUAGE", "English");
        String tagIds = envValue(env, "NEWS_TAG_IDS", "135861,135840,135862,144555");
        long pollMinutes = positiveLong(envValue(env, "NEWS_POLL_MINUTES", "5"), "NEWS_POLL_MINUTES");
        boolean postLatestOnStart = Boolean.parseBoolean(envValue(env, "NEWS_POST_LATEST_ON_START", "true"));
        BotState state = new BotState(Path.of(envValue(env, "NEWS_STATE_FILE", "state.properties")));
        LastSeenState lastSeen = new LastSeenState(Path.of(envValue(env, "STATE_FILE", ".state/last_seen.txt")));
        channelId = state.channelId(channelId);

        JDA jda = JDABuilder.createLight(token).build();
        try {
            jda.awaitReady();
        } catch (Exception e) {
            jda.shutdownNow();
            throw e;
        }
        NewsSiteClient site = new NewsSiteClient(tagIds);
        GeminiTranslator translator = new GeminiTranslator(geminiKey, modelList, language);
        DiscordPublisher publisher = new DiscordPublisher(jda, channelId);
        if (once) {
            try {
                checkForLatest(site, translator, publisher, state, lastSeen, postLatestOnStart);
            } finally {
                jda.shutdownNow();
                jda.awaitShutdown();
            }
            return;
        }

        jda.addEventListener(new SelectChannelListener(state, publisher));
        SelectChannelListener.register(jda);
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "news-poller");
            thread.setDaemon(false);
            return thread;
        });

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            scheduler.shutdownNow();
            jda.shutdown();
        }, "news-bot-shutdown"));

        scheduler.scheduleWithFixedDelay(() -> {
            try {
                checkForLatest(site, translator, publisher, state, lastSeen, postLatestOnStart);
            } catch (Exception e) {
                System.err.println("News poll failed; will retry next interval: " + e.getMessage());
                e.printStackTrace(System.err);
            }
        }, 0, pollMinutes, TimeUnit.MINUTES);
        System.out.println("News translator bot is running. Poll interval: " + pollMinutes + " minute(s).");
    }

    private static void checkForLatest(NewsSiteClient site, GeminiTranslator translator,
                                       DiscordPublisher publisher, BotState state,
                                       LastSeenState lastSeen,
                                       boolean postLatestOnStart) throws IOException, InterruptedException {
        NewsArticle latest = site.fetchLatest();
        String previousId = state.lastNewsId();
        String fingerprint = latest.id() + "\n" + latest.coverUrl();
        String previousFingerprint = lastSeen.read();
        if (fingerprint.equals(previousFingerprint)) {
            System.out.println("Latest item already posted; skipping translation: " + latest.id());
            return;
        }
        // Preserve the existing local startup-baseline behavior for state.properties created by older versions.
        if (previousFingerprint.isBlank() && latest.id().equals(previousId)) {
            System.out.println("Latest item already recorded in local bot state; skipping: " + latest.id());
            return;
        }

        if (previousId.isBlank() && !postLatestOnStart) {
            state.setLastNewsId(latest.id());
            System.out.println("Saved current latest item as baseline without posting: " + latest.title());
            return;
        }

        System.out.println("New latest item found: " + latest.title() + " (" + latest.id() + ")");
        ArticleDetail detail = site.fetchArticle(latest);
        String translation = translator.translate(latest, detail);
        publisher.publish(latest, detail, translation);
        lastSeen.markSeen(fingerprint);
        state.setLastNewsId(latest.id());
        System.out.println("Posted translation to Discord: " + latest.id());
    }

    private static String required(Dotenv env, String key) {
        String value = envValue(env, key, "").trim();
        if (value.isBlank()) throw new IllegalArgumentException("Set " + key + " in .env before starting the bot.");
        return value;
    }

    private static String envValue(Dotenv env, String key, String fallback) {
        String processValue = System.getenv(key);
        if (processValue != null) return processValue;
        return env.get(key, fallback);
    }

    private static long positiveLong(String value, String key) {
        try {
            long number = Long.parseLong(value);
            if (number > 0) return number;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(key + " must be a positive whole number.");
    }
}
