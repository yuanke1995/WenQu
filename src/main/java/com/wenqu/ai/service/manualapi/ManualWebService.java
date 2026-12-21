package com.wenqu.ai.service.manualapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.startup.ManualSeedService;
import com.wenqu.ai.vo.document.ManualContentVo;
import com.wenqu.ai.vo.document.ManualDocVo;
import com.wenqu.ai.vo.document.ManualSyncVo;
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

    public ResultJson<List<ManualDocVo>> documents() {
        List<String> bundled = manualSeedService.bundledFileNames();
        if (bundled.isEmpty()){ return ResultJson.ok(List.of()); }
        Map<String, AiDocument> synced = new LinkedHashMap<>();
        KnowledgeBase kb = kbService.builtinKb();
        if (kb != null) {
            for (AiDocument d : documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                    .eq(AiDocument::getKbId, kb.getId())
                    .eq(AiDocument::getDeleted, 0))) {
                synced.put(d.getFileName(), d);
            }
        }
        List<ManualDocVo> out = new ArrayList<>();
        for (String fileName : bundled) {
            AiDocument d = synced.get(fileName);
            out.add(new ManualDocVo(
                    d == null ? SRC_ID_PREFIX + fileName : d.getId(),
                    fileName,
                    displayTitle(fileName),
                    d == null ? 0 : d.getStatus(),
                    d == null ? 0 : d.getChunkCount(),
                    d == null ? null : d.getFailReason(),
                    d == null ? null : d.getUpdateTime()));
        }
        return ResultJson.ok(out);
    }

    public ResultJson<ManualSyncVo> sync() {
        Map<String, Object> r = manualSeedService.syncNow();
        if (Boolean.FALSE.equals(r.get("accepted"))) {
            return ResultJson.error(String.valueOf(r.get("reason")));
        }
        return ResultJson.ok(new ManualSyncVo(true, null,
                intOf(r.get("added")), intOf(r.get("rebuilt")), intOf(r.get("kept")),
                intOf(r.get("failed")), intOf(r.get("removed")), longOf(r.get("costMs"))), "同步完成");
    }

    public ResultJson<ManualContentVo> content(String id) {
        if (id != null && id.startsWith(SRC_ID_PREFIX)) {
            return ResultJson.ok(contentOf(null, id.substring(SRC_ID_PREFIX.length())));
        }
        KnowledgeBase kb = kbService.builtinKb();
        if (kb == null){ throw new BizException("手册篇目不存在"); }
        AiDocument doc = documentMapper.selectById(id);
        if (doc == null || Integer.valueOf(1).equals(doc.getDeleted())
                || !kb.getId().equals(doc.getKbId())) {
            throw new BizException("手册篇目不存在");
        }
        return ResultJson.ok(contentOf(doc, doc.getFileName()));
    }

    private ManualContentVo contentOf(AiDocument doc, String fileName) {
        if (fileName == null || !manualSeedService.bundledFileNames().contains(fileName)) {
            throw new BizException("手册篇目不存在");
        }
        String content = rawClasspathContent(fileName);
        boolean fromSource = content != null;
        if (content == null && doc != null){ content = joinChunks(doc.getId()); }
        return new ManualContentVo(
                doc != null ? doc.getId() : SRC_ID_PREFIX + fileName,
                fileName,
                displayTitle(fileName),
                doc == null ? 0 : doc.getStatus(),
                doc == null ? null : doc.getFailReason(),
                fromSource,
                content == null ? "" : content);
    }

    private static Integer intOf(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }

    private static Long longOf(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }

    static String displayTitle(String fileName) {
        if (fileName == null){ return ""; }
        String t = fileName.trim();
        if (t.toLowerCase().endsWith(".md")){ t = t.substring(0, t.length() - 3); }
        t = t.replaceFirst("^\\d+[-_ ]+", "");
        return t;
    }

    private String rawClasspathContent(String fileName) {
        try {
            Resource r = new PathMatchingResourcePatternResolver().getResource("classpath:manual/" + fileName);
            if (!r.exists()){ return null; }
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
            if (sb.length() > 0){ sb.append("\n\n"); }
            if (k.getTitle() != null && !k.getTitle().isBlank()) {
                sb.append("## ").append(k.getTitle().trim()).append("\n\n");
            }
            sb.append(k.getContent() == null ? "" : k.getContent());
        }
        return sb.toString();
    }
}
