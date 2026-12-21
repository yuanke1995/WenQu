package com.wenqu.ai.service.document;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 文档元数据缓存（docId → fileName）
 * 供引用标注使用；upload/delete/status 变更时调用 invalidate 立即失效本实例。
 * <p>
 * 多副本一致性：缓存条目带 TTL（10 分钟，命中即刷新）。其它实例对改名/删除的感知
 * 最多延迟一个 TTL 后自动回源自愈（DB 查不到/不一致即刷新），无需跨实例失效广播——
 * 展示型数据，代价远低于引入广播链路。invalidate 仍即时清除本实例缓存。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentMetaCache {

    /** 缓存条目有效期（秒）：cache.docMetaTtlSeconds 可配（默认 600=10 分钟）；过期后回源 DB 自愈
     *  （覆盖其它实例的改名/删除）。TTL 越长跨副本感知越慢，越短回源越频繁 */
    private long entryTtlMs() {
        return Math.max(1, configService.getInt("cache.docMetaTtlSeconds", 600)) * 1000L;
    }

    private final AiDocumentMapper documentMapper;
    private final ConfigService configService;
    private final Map<String, Entry> fileNameCache = new ConcurrentHashMap<>();

    /** 缓存条目（带过期时间；命中时刷新过期线，冷条目持续活跃） */
    private static final class Entry {
        final String name;
        /** 该文档所属知识库（每库配额用；与文件名同一行同一次回源取回，不另开查询路径） */
        final String kbId;
        volatile long expireAt;

        Entry(String name, String kbId, long expireAt) {
            this.name = name;
            this.kbId = kbId;
            this.expireAt = expireAt;
        }

        boolean fresh() {
            return expireAt > System.currentTimeMillis();
        }
    }

    /**
     * 获取文档文件名（含弃用文档也返回，引用需要）；未知返回 null
     */
    public String getFileName(String docId) {
        if (docId == null || docId.isBlank()) {
            log.warn("[DocumentMetaCache] docId 为空，无法查询文件名");
            return null;
        }
        Entry entry = fileNameCache.get(docId);
        if (entry != null && entry.fresh()) {
            entry.expireAt = System.currentTimeMillis() + entryTtlMs();
            return entry.name;
        }
        // 未命中或已过期：回源 DB（过期条目的旧名自愈为最新值/清除）
        try {
            AiDocument doc = documentMapper.selectById(docId);
            if (doc != null && doc.getFileName() != null && !doc.getFileName().isBlank()) {
                fileNameCache.put(docId,
                        new Entry(doc.getFileName(), doc.getKbId(), System.currentTimeMillis() + entryTtlMs()));
                return doc.getFileName();
            }
            // DB 中已不存在/文件名为空：清除本地陈旧缓存（跨副本删除/改名自愈）
            fileNameCache.remove(docId);
            log.warn("[DocumentMetaCache] 文档不存在或文件名为空: docId={}", docId);
        } catch (Exception e) {
            log.warn("[DocumentMetaCache] 查询文档名失败: docId={} error={}", docId, e.getMessage());
        }
        return null;
    }

    /**
     * 批量获取文件名：先查缓存（含 TTL 刷新），未命中/过期的批量回源补齐
     * （检索上下文循环内避免逐 hit 查库，冷缓存时每轮问答最多一次批量查询）
     */
    public Map<String, String> getFileNames(Collection<String> docIds) {
        Map<String, String> result = new HashMap<>();
        if (docIds == null || docIds.isEmpty()){ return result; }
        long now = System.currentTimeMillis();
        List<String> missing = collectMissingNames(docIds, result, now);
        if (missing.isEmpty()){ return result; }
        loadMissingNames(missing, result, now);
        return result;
    }

    private List<String> collectMissingNames(Collection<String> docIds, Map<String, String> result, long now) {
        List<String> missing = new ArrayList<>();
        for (String docId : docIds) {
            if (docId == null || docId.isBlank()){ continue; }
            Entry entry = fileNameCache.get(docId);
            if (entry != null && entry.fresh()) {
                entry.expireAt = now + entryTtlMs();
                result.put(docId, entry.name);
            } else {
                missing.add(docId);
            }
        }
        return missing;
    }

    private void loadMissingNames(List<String> missing, Map<String, String> result, long now) {
        try {
            List<AiDocument> docs = documentMapper.selectBatchIds(missing);
            for (AiDocument doc : docs) {
                if (doc != null && doc.getFileName() != null && !doc.getFileName().isBlank()) {
                    fileNameCache.put(doc.getId(), new Entry(doc.getFileName(), doc.getKbId(), now + entryTtlMs()));
                    result.put(doc.getId(), doc.getFileName());
                }
            }
            // 批量回源后仍缺失的 docId：清陈旧缓存（跨副本删除/改名自愈）
            for (String docId : missing) {
                if (!result.containsKey(docId)) {
                    fileNameCache.remove(docId);
                }
            }
        } catch (Exception e) {
            log.warn("[DocumentMetaCache] 批量查询文档名失败: error={}", e.getMessage());
        }
    }

    /**
     * 批量取文档所属知识库 ID（上下文按库分配额用）。与文件名共用同一份缓存条目与同一次批量回源，
     * 不另开查询路径——上下文填充循环每轮都要用它，多一份缓存就多一处会漂移的真源。
     * <p>查不到库的 docId 不出现在结果里：调用方按"库未知"放行该块，缓存失效不该变成"资料进不了上下文"。
     */
    public Map<String, String> getKbIds(Collection<String> docIds) {
        Map<String, String> result = new HashMap<>();
        if (docIds == null || docIds.isEmpty()){ return result; }
        long now = System.currentTimeMillis();
        List<String> missing = collectMissingKbIds(docIds, result, now);
        if (missing.isEmpty()){ return result; }
        loadMissingKbIds(missing, result, now);
        return result;
    }

    private List<String> collectMissingKbIds(Collection<String> docIds, Map<String, String> result, long now) {
        List<String> missing = new ArrayList<>();
        for (String docId : docIds) {
            if (docId == null || docId.isBlank()){ continue; }
            Entry entry = fileNameCache.get(docId);
            if (entry != null && entry.fresh()) {
                entry.expireAt = now + entryTtlMs();
                if (entry.kbId != null && !entry.kbId.isBlank()){ result.put(docId, entry.kbId); }
            } else {
                missing.add(docId);
            }
        }
        return missing;
    }

    private void loadMissingKbIds(List<String> missing, Map<String, String> result, long now) {
        try {
            for (AiDocument doc : documentMapper.selectBatchIds(missing)) {
                if (doc == null || doc.getKbId() == null || doc.getKbId().isBlank()){ continue; }
                String name = doc.getFileName() == null ? "" : doc.getFileName();
                fileNameCache.put(doc.getId(), new Entry(name, doc.getKbId(), now + entryTtlMs()));
                result.put(doc.getId(), doc.getKbId());
            }
        } catch (Exception e) {
            log.warn("[DocumentMetaCache] 批量查询文档所属库失败: error={}", e.getMessage());
        }
    }

    /**
     * 失效缓存（文档新增/删除/状态变更后调用；仅需清本实例——其它实例由 TTL 自愈）
     */
    public void invalidate(String docId) {
        if (docId != null){ fileNameCache.remove(docId); }
    }

    /**
     * 失效全部（批量操作后）
     */
    public void invalidateAll() {
        fileNameCache.clear();
    }
}
