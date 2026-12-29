package com.yrzx.newsbot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.List;
import java.util.Base64;

public final class GeminiTranslator {
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    private static final Map<String, ModelSettings> MODEL_SETTINGS = Map.of(
            "gemini-helium", new ModelSettings("low", Duration.ofSeconds(60)),
            "gemini-4-hydrogen", new ModelSettings("low", Duration.ofSeconds(60)),
            "gemini-3.5-flash-lite", new ModelSettings("minimal", Duration.ofSeconds(45))
    );
    private final String apiKey;
    private final List<String> models;
    private final String targetLanguage;

    public GeminiTranslator(String apiKey, String modelList, String targetLanguage) {
        this.apiKey = apiKey;
        this.models = Arrays.stream(modelList.split(","))
                .map(String::trim)
                .filter(model -> !model.isBlank())
                .distinct()
                .toList();
        if (this.models.isEmpty()) throw new IllegalArgumentException("GEMINI_MODELS must contain at least one model ID.");
        this.targetLanguage = targetLanguage;
    }

    public String translate(NewsArticle article, ArticleDetail detail) throws IOException, InterruptedException {
        IOException lastError = null;
        for (int i = 0; i < models.size(); i++) {
            String model = models.get(i);
            try {
                String translation = translateWithModel(model, article, detail);
                System.out.println("Translation completed with Gemini model: " + model);
                return translation;
            } catch (GeminiApiException e) {
                if (!shouldTryNextModel(e.statusCode())) throw e;
                lastError = e;
                logFailure(model, e.getMessage(), i + 1 < models.size() ? models.get(i + 1) : null);
            } catch (HttpTimeoutException e) {
                lastError = e;
                logFailure(model, "request timed out: " + e.getMessage(),
                        i + 1 < models.size() ? models.get(i + 1) : null);
            }
        }
        throw lastError == null ? new IOException("No Gemini model could be tried.")
                : new IOException("All configured Gemini models failed. Last failure: " + lastError.getMessage(), lastError);
    }

    private String translateWithModel(String model, NewsArticle article, ArticleDetail detail)
            throws IOException, InterruptedException {
        ModelSettings modelSettings = MODEL_SETTINGS.get(model);
        if (modelSettings == null) {
            throw new IllegalArgumentException("No request settings are defined for Gemini model: " + model);
        }
        JsonArray parts = new JsonArray();
        JsonObject prompt = new JsonObject();
        prompt.addProperty("text", """
                Translate this Chinese game news article into %s.
                Preserve the original meaning, names, dates, numbers, headings, bullet points, and order. Do not summarize.
                Preserve paragraph breaks, numbered and bulleted lists, and bold emphasis as Markdown where appropriate.
                Put a blank line between separate paragraphs and sections. Keep each list item on its own line.
                Keep every URL exactly unchanged; translate only its surrounding label or link text.
                Leave exact date and time text unchanged; the Discord publisher will localize it for each reader.
                Read any text visible in the attached article images (OCR) and translate that too; put image-derived text in the appropriate order.
                Do not invent missing or unreadable text. If an important portion is unreadable, mark it as [unreadable].
                Return only the finished translation, with the translated headline as the first line, then a blank line and the full article.

                Title: %s
                Author: %s
                Published: %s
                Article text:
                %s
                """.formatted(targetLanguage, detail.title(), blankAs(detail.author(), "not listed"),
                blankAs(detail.date(), article.date()), blankAs(detail.text(), "(No selectable article text; check attached image(s).")));
        parts.add(prompt);

        for (ArticleDetail.NewsImage image : detail.images()) {
            JsonObject imageData = new JsonObject();
            imageData.addProperty("mime_type", image.mimeType());
            imageData.addProperty("data", Base64.getEncoder().encodeToString(image.bytes()));
            JsonObject imagePart = new JsonObject();
            imagePart.add("inline_data", imageData);
            parts.add(imagePart);
        }

        JsonObject content = new JsonObject();
        content.add("parts", parts);
        JsonArray contents = new JsonArray();
        contents.add(content);
        JsonObject payload = new JsonObject();
        payload.add("contents", contents);
        JsonObject generationConfig = new JsonObject();
        generationConfig.addProperty("maxOutputTokens", 8192);
        JsonObject thinkingConfig = new JsonObject();
        thinkingConfig.addProperty("thinkingLevel", modelSettings.thinkingLevel());
        generationConfig.add("thinkingConfig", thinkingConfig);
        payload.add("generationConfig", generationConfig);

        String encodedModel = URLEncoder.encode(model, StandardCharsets.UTF_8).replace("+", "%20");
        String encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
        URI endpoint = URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + encodedModel
                + ":generateContent?key=" + encodedKey);
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(modelSettings.requestTimeout())
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new GeminiApiException(response.statusCode(), "Gemini API returned HTTP " + response.statusCode() + ": "
                    + response.body().substring(0, Math.min(1200, response.body().length())));
        }

        try {
            JsonObject result = JsonParser.parseString(response.body()).getAsJsonObject();
            JsonArray candidates = result.getAsJsonArray("candidates");
            if (candidates == null || candidates.isEmpty()) throw new IOException("Gemini returned no translation candidate.");
            JsonArray responseParts = candidates.get(0).getAsJsonObject()
                    .getAsJsonObject("content").getAsJsonArray("parts");
            StringBuilder text = new StringBuilder();
            responseParts.forEach(part -> {
                if (part.isJsonObject() && part.getAsJsonObject().has("text")) {
                    if (!text.isEmpty()) text.append('\n');
                    text.append(part.getAsJsonObject().get("text").getAsString());
                }
            });
            if (text.isEmpty()) throw new IOException("Gemini returned an empty translation.");
            return text.toString().trim();
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("Could not parse Gemini response.", e);
        }
    }

    private static String blankAs(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean shouldTryNextModel(int statusCode) {
        return statusCode == 429 || statusCode == 500 || statusCode == 502
                || statusCode == 503 || statusCode == 504;
    }

    private static void logFailure(String model, String reason, String nextModel) {
        if (nextModel == null) {
            System.err.println("Gemini model " + model + " failed: " + reason + "; no fallback model remains.");
        } else {
            System.err.println("Gemini model " + model + " failed: " + reason
                    + "; trying fallback model " + nextModel + ".");
        }
    }

    private record ModelSettings(String thinkingLevel, Duration requestTimeout) {}

    private static final class GeminiApiException extends IOException {
        private final int statusCode;

        private GeminiApiException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        private int statusCode() {
            return statusCode;
        }
    }
}
