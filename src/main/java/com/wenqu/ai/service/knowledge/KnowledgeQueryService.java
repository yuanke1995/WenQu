package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.KnowledgeChunkAssembler;
import com.wenqu.ai.service.QaIndexService;
import com.wenqu.ai.service.QaLogService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识块只读查询：无命中问题列表、按文档列块、按块列问答对。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KnowledgeQueryService {

    private final KnowledgeAccessGuard guard;
    private final KnowledgeMapper knowledgeMapper;
    private final QaLogService qaLogService;
    private final QaIndexService qaIndexService;
    private final KnowledgeChunkAssembler knowledgeChunkAssembler;

    /** 最近 30 天无检索命中问题（按频次降序，最多 50 条）。 */
    public List<Map<String, Object>> listUnmatched() {
        return qaLogService.listUnmatched();
    }

    /** 按文档列知识块（含签名字段）；仅文档可读者可用。 */
    public List<Map<String, Object>> listByDoc(String docId) {
        if (docId == null || docId.isBlank()) {
            throw new BizException("缺少 docId");
        }
        guard.requireDocReadable(guard.findDoc(docId));
        Map<String, Integer> qaCounts = qaIndexService.countByDoc(docId);
        return knowledgeMapper.selectList(new LambdaQueryWrapper<Knowledge>()
                        .eq(Knowledge::getDocId, docId)
                        .orderByAsc(Knowledge::getChunkIndex))
                // images 必须由 assembly 现场签名：库里的原始 URL 直接给前端，展开块即 401
                .stream().map(k -> knowledgeChunkAssembler.listRow(k, qaCounts.getOrDefault(k.getId(), 0)))
                .toList();
    }

    /** 知识块问答对只读列表；块随文档可读即可查看。 */
    public List<Map<String, Object>> listQa(String id) {
        Knowledge k = guard.requireChunk(id);
        guard.requireDocReadable(guard.docOfChunk(k));
        return qaIndexService.listByKnowledge(id).stream().map(qa -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", qa.getId());
            m.put("question", qa.getQuestion());
            m.put("answer", qa.getAnswer());
            return m;
        }).toList();
    }
}
