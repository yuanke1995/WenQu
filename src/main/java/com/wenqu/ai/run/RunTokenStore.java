package com.wenqu.ai.run;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import lombok.RequiredArgsConstructor;

/**
 * token 增量短期流（Redis list，不承诺持久）：重连以 DB 快照 + 结构事件为准，token 丢了由快照补齐。
 * <p>不带 seq（前端 token/process 按 pos 去重），只带 type/content/pos/ts。
 */
@Service
@RequiredArgsConstructor
public class RunTokenStore {

    private static final Duration TTL = Duration.ofMinutes(10);
    private static final long MAX_ENTRIES = 5000;

    private final StringRedisTemplate redis;

    private static String key(String runId) {
        return "run:tokens:" + runId;
    }

    /** 一条 token 流记录：seq 与结构事件共用同一 Run 序号空间。 */
    public record TokenEntry(long seq, String type, String content, Integer pos, LocalDateTime at) {
    }

    public void append(String runId, TokenEntry e) {
        Map<String, Object> entry = new LinkedHashMap<>();
        String k = key(runId);
        Long id = redis.opsForValue().increment(k + ":seq");
        entry.put("id", id == null ? 0L : id);
        entry.put("seq", e.seq());
        entry.put("type", e.type());
        entry.put("content", e.content() == null ? "" : e.content());
        if (e.pos() != null) {
            entry.put("pos", e.pos());
        }
        LocalDateTime at = e.at();
        entry.put("ts", at == null ? System.currentTimeMillis()
                : at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
        redis.opsForList().rightPush(k, JSON.toJSONString(entry));
        redis.opsForList().trim(k, -MAX_ENTRIES, -1);
        redis.expire(k, TTL);
        redis.expire(k + ":seq", TTL);
    }

    public List<Map<String, Object>> list(String runId) {
        List<String> raw = redis.opsForList().range(key(runId), 0, -1);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(raw.size());
        for (String s : raw) {
            try {
                Map<?, ?> m = JSON.parseObject(s, Map.class);
                if (m == null) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    entry.put(String.valueOf(e.getKey()), e.getValue());
                }
                out.add(entry);
            } catch (Exception ignored) {
                // 脏条目跳过；token 流不是持久真相源
            }
        }
        return out;
    }

    public void clear(String runId) {
        redis.delete(key(runId));
    }
}
