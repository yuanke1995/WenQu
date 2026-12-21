package com.wenqu.ai.sandbox;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 「预期为空」探测结果负缓存：读不存在的文件与零命中 glob 的短期记忆，写/执行后全量失效。
 */
final class SandboxEmptyProbeCache {

    private static final long EMPTY_PROBE_TTL_MS = 60_000;

    private final ConcurrentHashMap<String, Long> map = new ConcurrentHashMap<>();

    boolean hit(String key) {
        Long at = map.get(key);
        return at != null && System.currentTimeMillis() - at < EMPTY_PROBE_TTL_MS;
    }

    void remember(String key) {
        map.put(key, System.currentTimeMillis());
    }

    void remove(String key) {
        map.remove(key);
    }

    void invalidate() {
        if (!map.isEmpty()) {
            map.clear();
        }
    }
}
