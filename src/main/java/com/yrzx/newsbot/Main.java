package com.yrzx.newsbot;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.cdimascio.dotenv.Dotenv;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        boolean once = Arrays.asList(args).contains("--once");
        HealthServer healthServer = once ? null : startHealthServer();
        if (healthServer != null) {
            Runtime.getRuntime().addShutdownHook(new Thread(healthServer::stop, "health-server-shutdown"));
        }

        Dotenv env = Dotenv.configure().ignoreIfMissing().load();
        String token = required(env, "DISCORD_BOT_TOKEN");
        String legacyChannelId = envValue(env, "DISCORD_CHANNEL_ID", "").trim();
        Map<String, String> configuredChannels = parseChannelMap(envValue(env, "DISCORD_CHANNEL_MAP", ""));
        String geminiKey = required(env, "GEMINI_API_KEY");
        String modelList = envValue(env, "GEMINI_MODELS",
                envValue(env, "GEMINI_MODEL", "gemini-helium,gemini-4-hydrogen,gemini-3.5-flash-lite"));
        String language = envValue(env, "NEWS_TARGET_LANGUAGE", "English");
        String tagIds = envValue(env, "NEWS_TAG_IDS", "135861,135840,135862,144555");
        long pollMinutes = positiveLong(envValue(env, "NEWS_POLL_MINUTES", "5"), "NEWS_POLL_MINUTES");
        boolean postLatestOnStart = Boolean.parseBoolean(envValue(env, "NEWS_POST_LATEST_ON_START", "true"));
        Path botStatePath = writableStatePath(envValue(env, "NEWS_STATE_FILE", "state.properties"), "bot_state.properties");
        Path lastSeenPath = writableStatePath(envValue(env, "STATE_FILE", ".state/last_seen.txt"), "last_seen.txt");
        BotState state = new BotState(botStatePath);
        LastSeenState lastSeen = new LastSeenState(lastSeenPath);

        JDA jda = JDABuilder.createLight(token).build();
        try {
            jda.awaitReady();
        } catch (Exception e) {
            jda.shutdownNow();
            throw e;
        }
        migrateLegacyChannelSelection(jda, state);
        if (!legacyChannelId.isBlank()) {
            TextChannel legacyChannel = jda.getTextChannelById(legacyChannelId);
            if (legacyChannel != null) {
                configuredChannels.putIfAbsent(legacyChannel.getGuild().getId(), legacyChannelId);
            } else {
                System.err.println("DISCORD_CHANNEL_ID does not identify a channel visible to this bot; ignoring it.");
            }
        }
        NewsSiteClient site = new NewsSiteClient(tagIds);
        GeminiTranslator translator = new GeminiTranslator(geminiKey, modelList, language);
        DiscordPublisher publisher = new DiscordPublisher(jda, state, configuredChannels);
        if (once) {
            try {
                checkForLatest(site, translator, publisher, state, lastSeen, postLatestOnStart);
            } finally {
                jda.shutdownNow();
                jda.awaitShutdown();
            }
            return;
        }

        jda.addEventListener(new SelectChannelListener(state));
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

        publisher.ensureDestinationsConfigured();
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

    private static Map<String, String> parseChannelMap(String value) {
        Map<String, String> channels = new LinkedHashMap<>();
        if (value == null || value.isBlank()) return channels;
        for (String mapping : value.split("[;,\\r\\n]")) {
            if (mapping.isBlank()) continue;
            String[] parts = mapping.trim().split("=", 2);
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                throw new IllegalArgumentException("DISCORD_CHANNEL_MAP entries must use guildId=channelId format.");
            }
            channels.put(parts[0].trim(), parts[1].trim());
        }
        return channels;
    }

    private static Path writableStatePath(String configuredValue, String fallbackFileName) {
        Path configured = configuredValue == null || configuredValue.isBlank()
                ? Path.of(".state", fallbackFileName)
                : Path.of(configuredValue.trim());
        if (canWriteStateAt(configured)) return configured;

        Path localFallback = Path.of(".state", fallbackFileName);
        if (canWriteStateAt(localFallback)) {
            System.err.println("State path " + configured + " is unavailable; using " + localFallback + ".");
            return localFallback;
        }

        Path tempFallback = Path.of(System.getProperty("java.io.tmpdir"), "yrzx-newsbot", fallbackFileName);
        if (canWriteStateAt(tempFallback)) {
            System.err.println("State path " + configured + " is unavailable; using " + tempFallback + ".");
            return tempFallback;
        }
        throw new IllegalStateException("No writable state path is available for " + fallbackFileName + ".");
    }

    private static boolean canWriteStateAt(Path file) {
        Path absolute = file.toAbsolutePath().normalize();
        Path dataMount = Path.of("/data").toAbsolutePath().normalize();
        if (absolute.startsWith(dataMount) && !Files.isDirectory(dataMount)) return false;

        Path parent = absolute.getParent();
        if (parent == null) return false;
        try {
            Files.createDirectories(parent);
            if (!Files.isDirectory(parent) || !Files.isWritable(parent)) return false;
            if (Files.exists(absolute) && (!Files.isRegularFile(absolute) || !Files.isWritable(absolute))) return false;
            Path probe = Files.createTempFile(parent, ".newsbot-write-check-", ".tmp");
            Files.deleteIfExists(probe);
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    private static HealthServer startHealthServer() throws IOException {
        int port = configuredPort();
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "render-health-http");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", Main::handleHealthRequest);
        server.start();
        System.out.println("HTTP health server listening on 0.0.0.0:" + port);
        return new HealthServer(server, executor);
    }

    private static int configuredPort() {
        String value = System.getenv("PORT");
        if (value == null || value.isBlank()) return 10000;
        try {
            int port = Integer.parseInt(value.trim());
            if (port < 1 || port > 65535) throw new NumberFormatException("out of range");
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("PORT must be an integer from 1 to 65535.", e);
        }
    }

    private static void handleHealthRequest(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        boolean supportedPath = "/".equals(path) || "/health".equals(path);
        boolean head = "HEAD".equalsIgnoreCase(method);
        boolean get = "GET".equalsIgnoreCase(method);

        if (!supportedPath) {
            sendPlainText(exchange, 404, "not found", head);
            return;
        }
        if (!get && !head) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            sendPlainText(exchange, 405, "method not allowed", false);
            return;
        }
        sendPlainText(exchange, 200, "ok", head);
    }

    private static void sendPlainText(HttpExchange exchange, int status, String body, boolean head) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        try {
            exchange.sendResponseHeaders(status, head ? -1 : bytes.length);
            if (!head) {
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            }
        } finally {
            exchange.close();
        }
    }

    private static void migrateLegacyChannelSelection(JDA jda, BotState state) throws IOException {
        String legacyChannelId = state.legacyChannelId();
        if (legacyChannelId.isBlank()) return;
        TextChannel channel = jda.getTextChannelById(legacyChannelId);
        if (channel != null && !state.channelIds().containsKey(channel.getGuild().getId())) {
            state.setChannelId(channel.getGuild().getId(), channel.getId());
        }
    }

    private static long positiveLong(String value, String key) {
        try {
            long number = Long.parseLong(value);
            if (number > 0) return number;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(key + " must be a positive whole number.");
    }

    private record HealthServer(HttpServer server, ExecutorService executor) {
        private void stop() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
