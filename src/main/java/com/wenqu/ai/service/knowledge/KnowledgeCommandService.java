package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.KnowledgeCreateRequest;
import com.wenqu.ai.dto.KnowledgeStatusRequest;
import com.wenqu.ai.dto.KnowledgeUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.DocumentService;
import com.wenqu.ai.service.KnowledgeChunkWriteService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 知识块写入口编排：新增（自动向量化）/启停/编辑/删除，先走块与文档归属门槛再调用领域写服务。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KnowledgeCommandService {

    private final KnowledgeAccessGuard guard;
    private final KnowledgeChunkWriteService knowledgeChunkWriteService;
    private final DocumentService documentService;

    /** 手动新增知识块：trim 后交给写服务（标题/正文/关联文档校验在写服务）。 */
    public ResultJson create(KnowledgeCreateRequest body) {
        String title = body.getTitle() == null ? null : body.getTitle().trim();
        String content = body.getContent() == null ? null : body.getContent().trim();
        String docId = body.getDocId() == null ? null : body.getDocId().trim();
        KnowledgeChunkWriteService.CreateResult r = knowledgeChunkWriteService.create(title, content, docId);
        return r.embedded()
                ? ResultJson.ok(r.okBody(), "知识块已创建")
                : ResultJson.ok(r.okBody(), "知识块已创建（向量化失败，仅关键词可召回）");
    }

    /** 启停用知识块：校验状态、块存在且文档可管理后写状态并同步索引。 */
    public void updateStatus(String id, KnowledgeStatusRequest body) {
        Integer status = body.getStatus();
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException("非法状态（0=生效, 1=停用）");
        }
        Knowledge k = guard.requireChunk(id);
        guard.requireChunkManageable(k);
        knowledgeChunkWriteService.updateStatus(k, status);
    }

    /** 编辑知识块：块存在且文档可管理后交给 DocumentService 重向量化。 */
    public void update(String id, KnowledgeUpdateRequest body) {
        Knowledge k = guard.requireChunk(id);
        guard.requireChunkManageable(k);
        documentService.updateKnowledge(id, body.getTitle(), body.getContent());
    }

    /** 删除知识块：块存在且文档可管理后同步清理向量与文档块数。 */
    public void delete(String id) {
        Knowledge k = guard.requireChunk(id);
        guard.requireChunkManageable(k);
        documentService.deleteKnowledge(id);
    }
}
