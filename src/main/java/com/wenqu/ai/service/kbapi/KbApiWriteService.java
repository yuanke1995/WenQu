package com.wenqu.ai.service.kbapi;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.KbCreateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.quota.QuotaSubjectResolver;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 知识库对外 API 写操作：创建知识库（kb.write）、上传文档到可管知识库（kb.write）。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KbApiWriteService {

    private final KbApiAccessGuard guard;
    private final KnowledgeBaseService kbService;
    private final DocumentService documentService;
    private final RateLimitService rateLimitService;

    public ResultJson createKb(KbCreateRequest body) {
        guard.requireScope(ApiKeyService.SCOPE_KB_WRITE);
        checkWriteRate();
        String name = body == null ? null : body.getName();
        if (name == null || name.isBlank()) {
            throw new BizException("知识库名称不能为空");
        }
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("name", body.getName());
        raw.put("description", body.getDescription());
        raw.put("embeddingRef", body.getEmbeddingRef());
        raw.put("icon", body.getIcon());
        raw.put("queryParams", body.getQueryParams());
        raw.put("parseParams", body.getParseParams());
        raw.put("graphEnabled", body.getGraphEnabled());
        raw.put("graphModelRef", body.getGraphModelRef());
        KnowledgeBase kb = kbService.create(raw, RequestUser.uid());
        log.info("[KB-API] 建库 kb={} name={} by={} key={}",
                kb.getId(), kb.getName(), RequestUser.uid(), guard.apiKeyId());
        return ResultJson.ok(KbApiViews.kbBrief(KbApiViews.toMap(kb)));
    }

    public ResultJson uploadDoc(String id, MultipartFile file, String description) throws Exception {
        guard.requireScope(ApiKeyService.SCOPE_KB_WRITE);
        checkWriteRate();
        KnowledgeBase kb = kbService.get(id);
        if (kb == null || (kb.getBuiltin() != null && kb.getBuiltin() == 1) || !guard.canManageKb(kb)) {
            // 不可见与不可管同一文案：不泄露存在性，也不误导成「库不存在」
            throw new BizException(403, "知识库不存在或该身份不可向其上传文档");
        }
        if (description != null && description.length() > 500) {
            throw new BizException("文档描述过长（最多 500 字）");
        }
        AiDocument doc = documentService.upload(file, description, id, null);
        log.info("[KB-API] 上传文档 kb={} doc={} file={} by={} key={}", id, doc.getId(),
                file.getOriginalFilename(), RequestUser.uid(), guard.apiKeyId());
        return ResultJson.ok(KbApiViews.docBrief(doc));
    }

    private void checkWriteRate() {
        String identity = QuotaSubjectResolver.rateIdentity();
        rateLimitService.checkRateLimit("kbWrite", identity != null ? identity : RequestUser.uid());
    }
}
