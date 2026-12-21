package com.wenqu.ai.service.kbadmin;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.KbCreateRequest;
import com.wenqu.ai.dto.KbMoveDocRequest;
import com.wenqu.ai.dto.KbUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.knowledge.GraphDocMigration;
import com.wenqu.ai.service.knowledge.KbInsightsService;
import com.wenqu.ai.vo.kb.KbArchiveVo;
import com.wenqu.ai.vo.kb.KbIdVo;
import com.wenqu.ai.vo.kb.KbRowVo;
import com.wenqu.ai.service.knowledge.KbTransferService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.util.FileNameSanitizer;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库写操作与导入导出：新建/编辑（含换向量模型触发重嵌）/删除（级联清文档与图谱）、
 * 导入导出、归档恢复、移动文档（源/目标库双管理权 + 图谱随迁）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseCommandService {

    private final KnowledgeBaseAccessGuard guard;
    private final KnowledgeBaseService kbService;
    private final DocumentService documentService;
    private final KbTransferService kbTransferService;
    private final KbInsightsService kbInsightsService;
    private final GraphDocMigration graphDocMigration;

    public ResultJson<KbRowVo> create(KbCreateRequest body) {
        if (body == null || body.getName() == null || body.getName().isBlank()) {
            return ResultJson.error("知识库名称不能为空");
        }
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("name", body.getName());
        raw.put("description", body.getDescription());
        raw.put("icon", body.getIcon());
        raw.put("embeddingRef", body.getEmbeddingRef());
        raw.put("queryParams", body.getQueryParams());
        raw.put("parseParams", body.getParseParams());
        raw.put("graphEnabled", body.getGraphEnabled());
        raw.put("graphModelRef", body.getGraphModelRef());
        return ResultJson.ok(KbRowVo.of(kbService.create(raw, RequestUser.uid()), 0));
    }

    public ResultJson<KbRowVo> update(String id, KbUpdateRequest body) {
        KnowledgeBase before = guard.mustGet(id);
        guard.requireManage(before);
        KnowledgeBase after = kbService.update(id, body == null ? Map.of() : body.toMap());
        if (before != null && after != null) {
            String oldRef = before.getEmbeddingRef() == null ? "" : before.getEmbeddingRef();
            String newRef = after.getEmbeddingRef() == null ? "" : after.getEmbeddingRef();
            if (!oldRef.equals(newRef)) {
                List<String> docIds = new ArrayList<>(kbService.docIdsOf(List.of(id)));
                documentService.reembedKbAsync(id, docIds, oldRef, newRef);
            }
        }
        return ResultJson.ok(KbRowVo.of(after, 0));
    }

    public ResultJson<KbIdVo> delete(String id) {
        guard.requireManage(guard.mustGet(id));
        KnowledgeBase kb = guard.mustGet(id);
        if (kb.getIsDefault() != null && kb.getIsDefault() == 1) {
            return ResultJson.error("默认知识库不可删除");
        }
        if (kb.getBuiltin() != null && kb.getBuiltin() == 1) {
            return ResultJson.error("官方内置知识库不可删除（内容随版本自动同步）");
        }
        documentService.purgeByKb(id);
        String reason = kbService.delete(id);
        if (reason != null) {
            return ResultJson.error(reason);
        }
        return ResultJson.ok(new KbIdVo(id));
    }

    public void export(String id, HttpServletResponse response) throws IOException {
        KnowledgeBase kb = guard.mustGet(id);
        guard.requireManage(kb);
        String safeName = FileNameSanitizer.sanitize(kb.getName() == null ? "kb" : kb.getName(), 120);
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''"
                + URLEncoder.encode(safeName + "-" + id.substring(0, 8) + ".zip", StandardCharsets.UTF_8));
        String summary = kbTransferService.exportZip(id, response.getOutputStream());
        response.setHeader("X-Export-Summary", URLEncoder.encode(summary, StandardCharsets.UTF_8));
    }

    public ResultJson importFiles(String id, MultipartFile[] files, String conflictStrategy) {
        guard.requireManage(guard.mustGet(id));
        return ResultJson.ok(kbTransferService.importFiles(files, id, conflictStrategy));
    }

    public ResultJson importPreview(String id, MultipartFile[] files) {
        guard.requireManage(guard.mustGet(id));
        return ResultJson.ok(kbTransferService.previewFiles(files, id));
    }

    public ResultJson<KbArchiveVo> archive(String id, boolean archived) {
        guard.requireManage(guard.mustGet(id));
        return ResultJson.ok(kbInsightsService.archive(id, archived));
    }

    public ResultJson moveDoc(String docId, KbMoveDocRequest body) {
        Object kbId = body == null ? null : body.getKbId();
        String toKbId = kbId == null ? null : String.valueOf(kbId);
        AiDocument before = documentService.getDoc(docId);
        if (before == null) {
            return ResultJson.error("文档不存在");
        }
        String fromKbId = before.getKbId();
        guard.requireDocManage(before);
        guard.requireManage(fromKbId == null ? null : kbService.get(fromKbId));
        String defId = kbService.defaultId(RequestUser.uid());
        KnowledgeBase toKb = toKbId == null ? kbService.get(defId) : kbService.get(toKbId);
        if (toKb != null && toKb.getBuiltin() != null && toKb.getBuiltin() == 1) {
            throw new BizException("「" + toKb.getName() + "」为官方内置知识库，内容由系统随版本同步，不接受文档移入");
        }
        guard.requireManage(toKb);
        boolean ok = kbService.moveDoc(docId, toKbId, RequestUser.uid());
        if (ok) {
            graphDocMigration.migrateDocGraph(docId, fromKbId);
            documentService.migrateDocAsync(docId, fromKbId, toKbId);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("docId", docId);
        r.put("kbId", kbId);
        return ok ? ResultJson.ok(r) : ResultJson.error("文档不存在");
    }
}
