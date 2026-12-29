package com.yrzx.newsbot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class NewsSiteClient {
    private static final String LIST_API = "https://apps.game.qq.com/wmp/v3.1/";
    private static final String DETAIL_API = "https://apps.game.qq.com/wmp/v3.1/public/searchNews.php";
    private static final long MAX_IMAGE_BYTES = 12_000_000L;
    private static final int MAX_IMAGES = 8;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final String tagIds;

    public NewsSiteClient(String tagIds) {
        this.tagIds = tagIds;
    }

    public NewsArticle fetchLatest() throws IOException, InterruptedException {
        String callback = "newsCb" + System.currentTimeMillis();
        String url = LIST_API + "?p0=469&p1=searchNewsKeywordsList&page=1&pagesize=8"
                + "&order=sIdxTime&type=iTag&id=" + encode(tagIds)
                + "&source=web_pc&r0=script&r1=" + callback;
        JsonObject root = requestJson(url);
        JsonObject msg = object(root, "msg");
        JsonArray results = msg == null ? null : array(msg, "result");
        if (results == null || results.isEmpty()) {
            throw new IOException("Tencent news API returned no latest items.");
        }

        JsonObject item = results.get(0).getAsJsonObject();
        String id = value(item, "iNewsId");
        if (id.isBlank()) throw new IOException("Latest feed item did not include a news ID.");
        return new NewsArticle(
                id,
                value(item, "sTitle"),
                firstNonBlank(value(item, "sIdxTimeShort"), value(item, "sIdxTime"), value(item, "sCreated")),
                value(item, "sTagIds"),
                absoluteUrl(value(item, "sIMG"))
        );
    }

    public ArticleDetail fetchArticle(NewsArticle article) throws IOException, InterruptedException {
        String url = DETAIL_API + "?p0=469&id=" + encode(article.id())
                + "&source=web_m&r0=script&r1=NewsObj" + System.currentTimeMillis();
        JsonObject root = requestJson(url);
        JsonObject msg = object(root, "msg");
        if (msg == null) throw new IOException("Tencent article API returned no article content.");

        String html = value(msg, "sContent");
        Document content = Jsoup.parseBodyFragment(html);
        content.select("script,style,noscript").remove();
        String text = formattedText(content.body());
        Map<String, String> imageUrls = new LinkedHashMap<>();
        for (Element image : content.select("img[src]")) {
            String imageUrl = absoluteUrl(image.attr("src"));
            if (!imageUrl.isBlank()) imageUrls.putIfAbsent(imageUrl, mimeTypeFromUrl(imageUrl));
        }
        List<String> videoLinks = new ArrayList<>();
        for (Element media : content.select("iframe[src],video[src],video source[src]")) {
            addUnique(videoLinks, absoluteUrl(media.attr("src")));
        }
        for (Element link : content.select("a[href]")) {
            String linkUrl = absoluteUrl(link.attr("href"));
            if (isVideoLink(linkUrl)) addUnique(videoLinks, linkUrl);
        }
        // Some announcements are an image-only article with no body <img>; use its card cover as a fallback.
        if (imageUrls.isEmpty() && !article.coverUrl().isBlank()) {
            imageUrls.put(article.coverUrl(), mimeTypeFromUrl(article.coverUrl()));
        }

        List<ArticleDetail.NewsImage> images = new ArrayList<>();
        long totalBytes = 0;
        for (Map.Entry<String, String> entry : imageUrls.entrySet()) {
            if (images.size() >= MAX_IMAGES) break;
            byte[] bytes = downloadImage(entry.getKey());
            if (bytes == null || bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) continue;
            totalBytes += bytes.length;
            if (totalBytes > 20_000_000L) break;
            images.add(new ArticleDetail.NewsImage(entry.getKey(), entry.getValue(), bytes));
        }

        return new ArticleDetail(
                firstNonBlank(value(msg, "sTitle"), article.title()),
                value(msg, "sAuthor"),
                firstNonBlank(value(msg, "sIdxTime"), value(msg, "sCreated"), article.date()),
                text,
                images,
                videoLinks
        );
    }

    private static String formattedText(Element root) {
        StringBuilder text = new StringBuilder();
        appendFormatted(root, text);
        return text.toString()
                .replace('\u00a0', ' ')
                .replaceAll("[ \\t]+\\n", "\\n")
                .replaceAll("\\n{3,}", "\\n\\n")
                .trim();
    }

    private static void appendFormatted(Node node, StringBuilder out) {
        if (node instanceof TextNode textNode) {
            out.append(textNode.getWholeText());
            return;
        }
        if (!(node instanceof Element element)) return;

        String tag = element.normalName();
        if (tag.equals("img") || tag.equals("iframe") || tag.equals("video") || tag.equals("source")) return;

        boolean block = isBlock(tag);
        boolean paragraph = isParagraphBlock(tag);
        if (paragraph) ensureParagraphBreak(out);
        else if (block) ensureNewline(out);
        if (tag.matches("h[1-6]")) out.append("**");
        else if (tag.equals("strong") || tag.equals("b")) out.append("**");
        else if (tag.equals("em") || tag.equals("i")) out.append('*');
        else if (tag.equals("li")) {
            Element parent = element.parent();
            if (parent != null && parent.normalName().equals("ol")) {
                out.append(element.elementSiblingIndex() + 1).append(". ");
            } else {
                out.append("• ");
            }
        } else if (tag.equals("blockquote")) out.append("> ");

        if (tag.equals("a")) out.append('[');
        for (Node child : element.childNodes()) appendFormatted(child, out);
        if (tag.equals("a")) {
            String href = absoluteUrl(element.attr("href"));
            if (!href.isBlank() && !href.startsWith("javascript:")) out.append("](<").append(href).append(">)");
            else out.append(']');
        }

        if (tag.matches("h[1-6]") || tag.equals("strong") || tag.equals("b")) out.append("**");
        else if (tag.equals("em") || tag.equals("i")) out.append('*');
        if (paragraph) ensureParagraphBreak(out);
        else if (block) ensureNewline(out);
        if (tag.equals("br")) ensureNewline(out);
    }

    private static boolean isBlock(String tag) {
        return tag.matches("h[1-6]") || List.of("p", "div", "section", "article", "ul", "ol", "li",
                "blockquote", "table", "tr").contains(tag);
    }

    private static boolean isParagraphBlock(String tag) {
        return tag.matches("h[1-6]") || List.of("p", "div", "section", "article", "ul", "ol", "blockquote").contains(tag);
    }

    private static void ensureNewline(StringBuilder out) {
        if (!out.isEmpty() && out.charAt(out.length() - 1) != '\n') out.append('\n');
    }

    private static void ensureParagraphBreak(StringBuilder out) {
        if (out.isEmpty()) return;
        while (!out.isEmpty() && out.charAt(out.length() - 1) == '\n') {
            out.setLength(out.length() - 1);
        }
        out.append("\n\n");
    }

    private static boolean isVideoLink(String url) {
        String lower = url.toLowerCase();
        return lower.contains("v.qq.com") || lower.contains("video")
                || lower.matches(".*\\.(mp4|m3u8|mov|webm)(?:[?#].*)?$");
    }

    private static void addUnique(List<String> links, String url) {
        if (url != null && !url.isBlank() && !links.contains(url)) links.add(url);
    }

    private JsonObject requestJson(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", "Mozilla/5.0 (compatible; YRZXNewsTranslator/1.0)")
                .header("Accept", "application/json, text/javascript, */*")
                .GET()
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Tencent API returned HTTP " + response.statusCode());
        }
        String body = response.body();
        int start = body.indexOf('{');
        int end = body.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IOException("Could not parse Tencent API response.");
        try {
            return JsonParser.parseString(body.substring(start, end + 1)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Tencent API returned invalid JSON.", e);
        }
    }

    private byte[] downloadImage(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(35))
                .header("User-Agent", "Mozilla/5.0 (compatible; YRZXNewsTranslator/1.0)")
                .GET()
                .build();
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) return null;
        String contentType = response.headers().firstValue("Content-Type").orElse("").split(";")[0].trim().toLowerCase();
        if (contentType.startsWith("image/")) return response.body();
        String inferred = mimeTypeFromUrl(url);
        return inferred.startsWith("image/") ? response.body() : null;
    }

    private static String mimeTypeFromUrl(String url) {
        String path = url.toLowerCase();
        if (path.matches(".*\\.png(?:[?#].*)?$")) return "image/png";
        if (path.matches(".*\\.webp(?:[?#].*)?$")) return "image/webp";
        if (path.matches(".*\\.gif(?:[?#].*)?$")) return "image/gif";
        return "image/jpeg";
    }

    private static String absoluteUrl(String url) {
        if (url == null || url.isBlank()) return "";
        if (url.startsWith("//")) return "https:" + url;
        if (url.startsWith("http://")) return "https://" + url.substring("http://".length());
        return url;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static JsonObject object(JsonObject parent, String name) {
        JsonElement element = parent == null ? null : parent.get(name);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static JsonArray array(JsonObject parent, String name) {
        JsonElement element = parent == null ? null : parent.get(name);
        return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
    }

    private static String value(JsonObject object, String name) {
        if (object == null || !object.has(name) || object.get(name).isJsonNull()) return "";
        try { return object.get(name).getAsString().trim(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return "";
    }
}
