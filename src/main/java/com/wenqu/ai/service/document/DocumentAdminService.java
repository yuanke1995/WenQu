package com.wenqu.ai.service.document;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.DocumentService;
import com.wenqu.ai.service.KbVectorStoreRegistry;
import com.wenqu.ai.service.KnowledgeBaseService;
import com.wenqu.ai.vo.document.DocumentHealthVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 文档运维端点编排（仅管理员）：命中统计、知识库健康度、向量索引诊断、同模型重建库向量。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class DocumentAdminService {

    private final DocumentAccessGuard guard;
    private final DocumentService documentService;
    private final KnowledgeBaseService kbService;
    private final KbVectorStoreRegistry kbVectorStores;

    public ResultJson<Map<String, Long>> stats() {
        if (!guard.isAdmin()) {
            throw new BizException("仅管理员可查看文档命中统计");
        }
        return ResultJson.ok(documentService.statsHitCounts());
    }

    public ResultJson<DocumentHealthVo> health() {
        if (!guard.isAdmin()) {
            throw new BizException("仅管理员可查看知识库健康度");
        }
        return ResultJson.ok(documentService.healthReport());
    }

    public ResultJson<Map<String, Object>> vectorDiagnose(String kbId) {
        if (!guard.isAdmin()) {
            throw new BizException("仅管理员可查看向量索引诊断");
        }
        return ResultJson.ok(kbVectorStores.diagnose(kbId));
    }

    public ResultJson<String> rebuildKb(String kbId) {
        if (!guard.isAdmin()) {
            throw new BizException("仅管理员可重建库向量");
        }
        var kb = kbService.get(kbId);
        if (kb == null) {
            throw new BizException("知识库不存在");
        }
        if (kb.getEmbeddingRef() == null || kb.getEmbeddingRef().isBlank()) {
            throw new BizException("该知识库未绑定向量模型，无法重建");
        }
        documentService.rebuildKbVectorsAsync(kbId);
        return ResultJson.ok("已提交重建任务（异步执行，耗时取决于块数与嵌入模型速度）");
    }
}
