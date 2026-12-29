package com.yrzx.newsbot;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;

import java.awt.Color;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DiscordPublisher {
    private static final int MAX_DESCRIPTION_LENGTH = 3600;
    private static final int MAX_EMBEDS_PER_MESSAGE = 10;
    private static final ZoneId SOURCE_TIME_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern ENGLISH_DATE_TIME = Pattern.compile(
            "(?i)\\b(January|Jan|February|Feb|March|Mar|April|Apr|May|June|Jun|July|Jul|August|Aug|September|Sep|October|Oct|November|Nov|December|Dec)\\s+(\\d{1,2}),?\\s+(\\d{4})(?:\\s+at)?\\s+(\\d{1,2}):(\\d{2})\\s*(AM|PM)?\\b");
    private static final Pattern NUMERIC_DATE_TIME = Pattern.compile(
            "\\b(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})[ T](\\d{1,2}):(\\d{2})\\b");
    private static final Pattern CHINESE_DATE_TIME = Pattern.compile(
            "(?<!\\d)(\\d{4})年(\\d{1,2})月(\\d{1,2})日\\s*(\\d{1,2})[:：](\\d{2})");
    private static final Map<String, Month> MONTHS = Map.ofEntries(
            Map.entry("jan", Month.JANUARY), Map.entry("feb", Month.FEBRUARY),
            Map.entry("mar", Month.MARCH), Map.entry("apr", Month.APRIL),
            Map.entry("may", Month.MAY), Map.entry("jun", Month.JUNE),
            Map.entry("jul", Month.JULY), Map.entry("aug", Month.AUGUST),
            Map.entry("sep", Month.SEPTEMBER), Map.entry("oct", Month.OCTOBER),
            Map.entry("nov", Month.NOVEMBER), Map.entry("dec", Month.DECEMBER)
    );
    private final JDA jda;
    private final BotState state;
    private final Map<String, String> configuredChannels;

    public DiscordPublisher(JDA jda, BotState state, Map<String, String> configuredChannels) {
        this.jda = jda;
        this.state = state;
        this.configuredChannels = new LinkedHashMap<>(configuredChannels);
    }

    public void ensureDestinationsConfigured() throws IOException {
        resolveDestinationChannels();
    }

    public void publish(NewsArticle article, ArticleDetail detail, String translatedText) throws IOException {
        List<TextChannel> channels = resolveDestinationChannels();

        TranslationParts translation = splitHeadline(localizeDateTimes(translatedText), article.title());
        List<String> bodyChunks = split(translation.body(), MAX_DESCRIPTION_LENGTH);
        List<MessageEmbed> embeds = new ArrayList<>();

        EmbedBuilder first = new EmbedBuilder()
                .setTitle(discordSafeTitle(translation.headline()), article.articleUrl())
                .setColor(new Color(255, 193, 7))
                .setDescription(bodyChunks.get(0).isBlank() ? "(No translated body text.)" : bodyChunks.get(0))
                .setFooter("Translated from Chinese | " + (detail.author().isBlank() ? "Official news" : detail.author()));

        List<ArticleDetail.NewsImage> images = detail.images();
        if (!images.isEmpty()) {
            first.setImage(images.get(0).url());
        } else if (!article.coverUrl().isBlank()) {
            first.setImage(article.coverUrl());
        }

        String media = formatMediaLinks(detail.videoLinks());
        if (!media.isBlank() && media.length() <= 1024) {
            first.addField("Video / media", media, false);
        }
        embeds.add(first.build());

        for (int i = 1; i < bodyChunks.size(); i++) {
            embeds.add(new EmbedBuilder()
                    .setTitle(discordSafeTitle(translation.headline()) + " (continued)", article.articleUrl())
                    .setColor(new Color(255, 193, 7))
                    .setDescription(bodyChunks.get(i))
                    .build());
        }

        for (int i = 1; i < images.size(); i++) {
            embeds.add(new EmbedBuilder()
                    .setTitle("Article image " + (i + 1), article.articleUrl())
                    .setColor(new Color(255, 193, 7))
                    .setImage(images.get(i).url())
                    .build());
        }

        if (!media.isBlank() && media.length() > 1024) {
            for (String mediaChunk : split(media, MAX_DESCRIPTION_LENGTH)) {
                embeds.add(new EmbedBuilder()
                        .setTitle("Video / media links", article.articleUrl())
                        .setColor(new Color(255, 193, 7))
                        .setDescription(mediaChunk)
                        .build());
            }
        }

        for (TextChannel channel : channels) {
            for (int start = 0; start < embeds.size(); start += MAX_EMBEDS_PER_MESSAGE) {
                int end = Math.min(start + MAX_EMBEDS_PER_MESSAGE, embeds.size());
                channel.sendMessageEmbeds(embeds.subList(start, end)).complete();
            }
        }
    }

    private List<TextChannel> resolveDestinationChannels() throws IOException {
        // Keep Render's environment-provided map as the baseline; per-guild slash selections override it.
        Map<String, String> routes = new LinkedHashMap<>(configuredChannels);
        routes.putAll(state.channelIds());
        if (routes.isEmpty()) {
            throw new IllegalStateException("No announcement channels are configured. Run /selectchannel in each server, "
                    + "or set DISCORD_CHANNEL_MAP for one-shot GitHub Actions runs.");
        }

        List<TextChannel> channels = new ArrayList<>();
        for (Map.Entry<String, String> route : routes.entrySet()) {
            TextChannel channel = jda.getTextChannelById(route.getValue());
            if (channel == null || !channel.getGuild().getId().equals(route.getKey())) {
                throw new IllegalStateException("Configured channel " + route.getValue()
                        + " is not available in Discord server " + route.getKey() + ".");
            }
            if (!channel.getGuild().getSelfMember().hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND)) {
                throw new IllegalStateException("The bot needs View Channel and Send Messages permission in "
                        + channel.getAsMention() + ".");
            }
            channels.add(channel);
        }
        return channels;
    }

    private static TranslationParts splitHeadline(String text, String sourceTitle) {
        String value = text == null ? "" : text.trim();
        int newline = value.indexOf('\n');
        if (newline < 0) return new TranslationParts(sourceTitle, value);

        String headline = value.substring(0, newline).trim()
                .replaceAll("^#{1,6}\\s*", "")
                .replaceAll("^\\*{1,2}(.*)\\*{1,2}$", "$1")
                .trim();
        String body = value.substring(newline + 1).stripLeading();
        if (headline.isBlank() || headline.length() > 256) return new TranslationParts(sourceTitle, value);
        return new TranslationParts(headline, body);
    }

    private static String discordSafeTitle(String title) {
        String safe = title == null || title.isBlank() ? "Official news translation" : title;
        return safe.length() <= 256 ? safe : safe.substring(0, 253) + "...";
    }

    private static String formatMediaLinks(List<String> links) {
        if (links == null || links.isEmpty()) return "";
        StringBuilder formatted = new StringBuilder();
        for (int i = 0; i < links.size(); i++) {
            if (!formatted.isEmpty()) formatted.append('\n');
            formatted.append("[Video ").append(i + 1).append("](<")
                    .append(links.get(i)).append(">)");
        }
        return formatted.toString();
    }

    private static String localizeDateTimes(String text) {
        if (text == null || text.isBlank()) return text;
        String localized = replaceDateTimes(ENGLISH_DATE_TIME, text, matcher -> {
            Month month = MONTHS.get(matcher.group(1).substring(0, 3).toLowerCase(Locale.ROOT));
            int hour = Integer.parseInt(matcher.group(4));
            String meridiem = matcher.group(6);
            if (meridiem != null) {
                if (hour < 1 || hour > 12) throw new DateTimeException("Invalid 12-hour time");
                if (hour == 12) hour = 0;
                if (meridiem.equalsIgnoreCase("PM")) hour += 12;
            }
            return discordTimestamp(Integer.parseInt(matcher.group(3)), month.getValue(),
                    Integer.parseInt(matcher.group(2)), hour, Integer.parseInt(matcher.group(5)));
        });
        localized = replaceDateTimes(NUMERIC_DATE_TIME, localized, matcher -> discordTimestamp(
                Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)),
                Integer.parseInt(matcher.group(5))));
        return replaceDateTimes(CHINESE_DATE_TIME, localized, matcher -> discordTimestamp(
                Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)),
                Integer.parseInt(matcher.group(5))));
    }

    private static String replaceDateTimes(Pattern pattern, String text, DateTimeReplacement replacement) {
        Matcher matcher = pattern.matcher(text);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String replacementText;
            try {
                replacementText = replacement.replace(matcher);
            } catch (DateTimeException | NumberFormatException e) {
                replacementText = matcher.group();
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacementText));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String discordTimestamp(int year, int month, int day, int hour, int minute) {
        long epoch = LocalDateTime.of(year, month, day, hour, minute)
                .atZone(SOURCE_TIME_ZONE)
                .toEpochSecond();
        return "<t:" + epoch + ":F>";
    }

    private static List<String> split(String text, int limit) {
        List<String> result = new ArrayList<>();
        String remaining = text == null ? "" : text.trim();
        while (remaining.length() > limit) {
            int splitAt = remaining.lastIndexOf('\n', limit);
            if (splitAt < limit / 2) splitAt = remaining.lastIndexOf(' ', limit);
            if (splitAt < limit / 2) splitAt = limit;
            result.add(remaining.substring(0, splitAt).trim());
            remaining = remaining.substring(splitAt).trim();
        }
        if (!remaining.isBlank()) result.add(remaining);
        if (result.isEmpty()) result.add("");
        return result;
    }

    private record TranslationParts(String headline, String body) {}

    @FunctionalInterface
    private interface DateTimeReplacement {
        String replace(Matcher matcher);
    }
}
