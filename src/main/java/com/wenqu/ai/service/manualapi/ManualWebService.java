package com.wenqu.ai.service.manualapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.KnowledgeBaseService;
import com.wenqu.ai.startup.ManualSeedService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 帮助中心只读手册查询与官方手册同步。 */
@Service
@RequiredArgsConstructor
public class ManualWebService {

    private static final String SRC_ID_PREFIX = "src:";

    private final KnowledgeBaseService kbService;
    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final ManualSeedService manualSeedService;

    public ResultJson documents() {
        List<String> bundled = manualSeedService.bundledFileNames();
        if (bundled.isEmpty()) return ResultJson.ok(List.of());
        Map<String, AiDocument> synced = new LinkedHashMap<>();
        KnowledgeBase kb = kbService.builtinKb();
        if (kb != null) {
            for (AiDocument d : documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                    .eq(AiDocument::getKbId, kb.getId())
                    .eq(AiDocument::getDeleted, 0))) {
                synced.put(d.getFileName(), d);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String fileName : bundled) {
            AiDocument d = synced.get(fileName);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d == null ? SRC_ID_PREFIX + fileName : d.getId());
            m.put("fileName", fileName);
            m.put("title", displayTitle(fileName));
            m.put("status", d == null ? 0 : d.getStatus());
            m.put("chunkCount", d == null ? 0 : d.getChunkCount());
            m.put("failReason", d == null ? null : d.getFailReason());
            m.put("updateTime", d == null ? null : d.getUpdateTime());
            out.add(m);
        }
        return ResultJson.ok(out);
    }

    public ResultJson sync() {
        Map<String, Object> r = manualSeedService.syncNow();
        if (Boolean.FALSE.equals(r.get("accepted"))) {
            return ResultJson.error(String.valueOf(r.get("reason")));
        }
        return ResultJson.ok(r, "同步完成");
    }

    public ResultJson content(String id) {
        if (id != null && id.startsWith(SRC_ID_PREFIX)) {
            return ResultJson.ok(contentOf(null, id.substring(SRC_ID_PREFIX.length())));
        }
        KnowledgeBase kb = kbService.builtinKb();
        if (kb == null) throw new BizException("手册篇目不存在");
        AiDocument doc = documentMapper.selectById(id);
        if (doc == null || Integer.valueOf(1).equals(doc.getDeleted())
                || !kb.getId().equals(doc.getKbId())) {
            throw new BizException("手册篇目不存在");
        }
        return ResultJson.ok(contentOf(doc, doc.getFileName()));
    }

    private Map<String, Object> contentOf(AiDocument doc, String fileName) {
        if (fileName == null || !manualSeedService.bundledFileNames().contains(fileName)) {
            throw new BizException("手册篇目不存在");
        }
        String content = rawClasspathContent(fileName);
        boolean fromSource = content != null;
        if (content == null && doc != null) content = joinChunks(doc.getId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", doc != null ? doc.getId() : SRC_ID_PREFIX + fileName);
        m.put("fileName", fileName);
        m.put("title", displayTitle(fileName));
        m.put("status", doc == null ? 0 : doc.getStatus());
        m.put("failReason", doc == null ? null : doc.getFailReason());
        m.put("fromSource", fromSource);
        m.put("content", content == null ? "" : content);
        return m;
    }

    static String displayTitle(String fileName) {
        if (fileName == null) return "";
        String t = fileName.trim();
        if (t.toLowerCase().endsWith(".md")) t = t.substring(0, t.length() - 3);
        t = t.replaceFirst("^\\d+[-_ ]+", "");
        return t;
    }

    private String rawClasspathContent(String fileName) {
        try {
            Resource r = new PathMatchingResourcePatternResolver().getResource("classpath:manual/" + fileName);
            if (!r.exists()) return null;
            byte[] bytes = r.getContentAsByteArray();
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private String joinChunks(String docId) {
        List<Knowledge> chunks = knowledgeMapper.selectList(new LambdaQueryWrapper<Knowledge>()
                .eq(Knowledge::getDocId, docId)
                .orderByAsc(Knowledge::getChunkIndex));
        StringBuilder sb = new StringBuilder();
        for (Knowledge k : chunks) {
            if (sb.length() > 0) sb.append("\n\n");
            if (k.getTitle() != null && !k.getTitle().isBlank()) {
                sb.append("## ").append(k.getTitle().trim()).append("\n\n");
            }
            sb.append(k.getContent() == null ? "" : k.getContent());
        }
        return sb.toString();
    }
}
