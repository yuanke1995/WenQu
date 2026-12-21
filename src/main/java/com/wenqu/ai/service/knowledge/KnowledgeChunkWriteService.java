package com.wenqu.ai.service.knowledge;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 知识块写路径业务（从 {@code KnowledgeController} 下沉）：手动新增（含向量化）、启停（含索引同步）。
 *
 * <p>权限判据（文档可管理）由 Controller 先行校验后传入目标文档，本类不碰 request/可见性——
 * 那是 HTTP 层「谁能改」的关注点。本类只做「改什么、怎么改、索引/向量怎么跟」。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeChunkWriteService {

    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;
    private final DocumentService documentService;
    private final KeywordIndexService keywordIndexService;
    private final AuditService audit;

    /**
     * 启停知识块：状态校验 + 文档解析中拦截 + 索引同步（best-effort）。
     *
     * @param k 已确认存在且调用者有权管理的知识块（Controller 传入）
     */
    public void updateStatus(Knowledge k, int status) {
        if (status != 0 && status != 1){ throw new BizException("非法状态（0=生效, 1=停用）"); }
        if (k.getDocId() != null && !k.getDocId().isBlank()) {
            AiDocument doc = documentMapper.selectById(k.getDocId());
            if (doc != null && doc.getStatus() != null && doc.getStatus() == 2) {
                throw new BizException("文档解析中，暂不可操作");
            }
        }
        Knowledge upd = new Knowledge();
        upd.setId(k.getId());
        upd.setStatus(status);
        knowledgeMapper.updateById(upd);
        // 关键词索引同步：停用移除、恢复回写（best-effort；MySQL LIKE 路由 SQL 过滤兜底）
        try {
            if (status == 1){ keywordIndexService.deleteChunks(List.of(k.getId())); }
            else { keywordIndexService.indexChunks(List.of(k)); }
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 知识块 {} 状态切换索引同步失败: {}", k.getId(), e.getMessage());
        }
        audit.record("[AUDIT] 知识块{} operator={} id={} title={}", status == 1 ? "停用" : "启用",
                RequestUser.uid(), k.getId(), k.getTitle());
    }

    /**
     * 手动新增知识块（自动生成向量）。向量化失败不静默——响应里显式告知「仅关键词可召回」。
     *
     * @return 新建的知识块（id 已回填）与是否向量化成功
     */
    public CreateResult create(String title, String content, String docId) {
        if (title == null || title.isBlank()){ throw new BizException("标题不能为空"); }
        if (title.length() > 200){ throw new BizException("标题过长（最多200字）"); }
        if (content == null || content.isBlank()){ throw new BizException("内容不能为空"); }
        // docId 存在性校验（填了无效 docId 会导致检索 inSql 排除、知识块入死区）
        if (docId != null && !docId.isBlank()) {
            Long cnt = documentMapper.selectCount(new LambdaQueryWrapper<AiDocument>()
                    .eq(AiDocument::getId, docId).eq(AiDocument::getStatus, 0));
            if (cnt == null || cnt == 0){ throw new BizException("关联文档不存在或已停用"); }
        }
        Knowledge k = new Knowledge();
        k.setTitle(title);
        k.setContent(content);
        k.setStatus(0);
        k.setDocId(docId != null && !docId.isBlank() ? docId : null);
        k.setContentHash(documentService.contentHash(title, content));
        // 先入库，再生成向量（fail-loud：向量化失败要在响应中显式告知，不再静默"已创建"）
        knowledgeMapper.insert(k);
        boolean embedded = documentService.embedAndStore(k, k.getContent());
        return new CreateResult(k, embedded);
    }

    /** 新增结果：知识块 + 是否向量化成功（false 时调用方提示仅关键词可召回）。 */
    public record CreateResult(Knowledge chunk, boolean embedded) {
        /** 向量化失败时的提示体（成功返回空 Map）。 */
        public Map<String, Object> okBody() {
            return embedded
                    ? Map.of("id", chunk.getId())
                    : Map.of("id", chunk.getId(), "warn", "知识块已创建但向量化失败，仅可关键词检索（可重新编辑触发向量化）");
        }
    }
}
