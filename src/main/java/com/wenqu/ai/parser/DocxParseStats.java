package com.wenqu.ai.parser;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Docx 单次解析统计容器（fail-loud：截断/跳过/失败计数，供解析终态 desc 展示）。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
final class DocxParseStats {

    /** 解析统计通道：计数数组 [0]=maxImages截断张数 [1]=类型跳过张数 [2]=落盘失败张数 */
    private final ConcurrentMap<String, int[]> parseStats = new ConcurrentHashMap<>();

    int[] statsFor(String docId) {
        return parseStats.computeIfAbsent(docId, k -> new int[3]);
    }

    Map<String, Integer> statsOf(String docId) {
        int[] s = parseStats.get(docId);
        if (s == null){ return Map.of("truncated", 0, "typeSkipped", 0, "persistFailed", 0); }
        return Map.of("truncated", s[0], "typeSkipped", s[1], "persistFailed", s[2]);
    }

    void clear(String docId) {
        parseStats.remove(docId);
    }
}
