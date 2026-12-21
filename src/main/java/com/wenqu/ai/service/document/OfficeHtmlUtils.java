package com.wenqu.ai.service.document;

/** Office 文档转换共用的小工具：HTML 骨架与转义。 */
final class OfficeHtmlUtils {

    private OfficeHtmlUtils() {
    }

    static String page(String body) {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body>" + body + "</body></html>";
    }

    static String textToHtml(String text) {
        return page("<pre>" + escapeHtml(text) + "</pre>");
    }

    static String escapeHtml(String s) {
        if (s == null){ return ""; }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
