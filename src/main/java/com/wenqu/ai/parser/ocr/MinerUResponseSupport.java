package com.wenqu.ai.parser.ocr;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * MinerU 响应解析（从 {@link MinerUOcrEngine} 抽出）：zip 取 markdown、错误详情摘要。
 */
@Slf4j
final class MinerUResponseSupport {

    private static final int DETAIL_MAX_CHARS = 200;

    private MinerUResponseSupport() {
    }

    /** 从 MinerU 响应 zip 中提取第一个 .md 条目（整份 markdown）。 */
    static String extractMarkdown(byte[] zipBytes) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            List<String> seen = new ArrayList<>();
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()){ continue; }
                String name = entry.getName();
                if (name.toLowerCase().endsWith(".md")) {
                    return new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                }
                seen.add(name);
                zis.closeEntry();
            }
            log.warn("[MinerU] zip 中无 .md 条目，实际条目: {}", seen);
            return null;
        }
    }

    /** 错误详情摘要：优先取 JSON 的 detail 字段，否则原文截断。 */
    static String abbreviateDetail(byte[] body) {
        if (body == null || body.length == 0){ return ""; }
        try {
            JSONObject err = JSON.parseObject(new String(body, StandardCharsets.UTF_8));
            Object detail = err.get("detail");
            if (detail != null){ return abbreviate(String.valueOf(detail)); }
        } catch (Exception ignored) {
            // 非 JSON 响应体，走原文截断
        }
        return abbreviate(new String(body, StandardCharsets.UTF_8));
    }

    static String abbreviate(String s) {
        if (s == null){ return ""; }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= DETAIL_MAX_CHARS ? t : t.substring(0, DETAIL_MAX_CHARS) + "…";
    }
}
