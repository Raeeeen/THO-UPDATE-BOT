package com.yrzx.newsbot;

public record NewsArticle(String id, String title, String date, String category, String coverUrl) {
    public String articleUrl() {
        return "https://yirenzhixia.qq.com/web202611/newsdetail.html?newsid=" + id;
    }
}
