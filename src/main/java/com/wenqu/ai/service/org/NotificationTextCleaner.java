package com.wenqu.ai.service.org;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 通知文案清洗：折叠空白 → 去 URL 的 query/fragment → 长 URL 只留 host/… → 截断。 */
final class NotificationTextCleaner {

    /**
     * URL 正则刻意在中文标点/括号处收口，避免把正文里的「」」一并吃掉。
     * 历史脏数据由前端渲染层用同一规则再洗一遍，新数据在这里落库前就干净。
     */
    private static final Pattern URL_PATTERN =
            Pattern.compile("https?://[^\\s，。；、）)】」》]+");

    private NotificationTextCleaner() {
    }

    /** 通知文案清洗：折叠空白 → 去 URL 的 query/fragment → 长 URL 只留 host/… → 截断。 */
    static String clean(String s, int max) {
        if (s == null){ return null; }
        String t = s.trim().replaceAll("\\s+", " ");
        Matcher m = URL_PATTERN.matcher(t);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String url = m.group();
            String base = url.split("[?#]", 2)[0].replaceFirst("^https?://", "");
            String replacement;
            if (base.length() > 48) {
                String host = base.split("/", 2)[0];
                replacement = host + "/…";
            } else {
                replacement = base;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return abbreviate(sb.toString(), max);
    }

    /** 截断（appendOnly 简版：超长截 + 省略号） */
    private static String abbreviate(String s, int max) {
        if (s == null){ return null; }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
