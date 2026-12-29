package com.yrzx.newsbot;

import java.util.List;

public record ArticleDetail(String title, String author, String date, String text,
                            List<NewsImage> images, List<String> videoLinks) {
    public record NewsImage(String url, String mimeType, byte[] bytes) {}
}
