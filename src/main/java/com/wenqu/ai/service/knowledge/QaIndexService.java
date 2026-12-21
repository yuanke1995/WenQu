package com.wenqu.ai.service.knowledge;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.mapper.KnowledgeQaMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeQa;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.document.DocumentAclTags;

/**
 * QA 增强检索索引服务（对标 FastGPT 问答对模式）
 * <p>
 * 解析期按块调对话模型生成问答对，按「问法」向量化入库：
 * 用户问法与生成问法的语义距离通常远小于问法与正文的距离 ⇒ 问法命中率显著提升；
 * 命中后经 knowledge_id 取回来源块正文进上下文与引用（问法本身不进上下文）。
 * <p>
 * 关键设计（受 RedisVectorStore 语义约束）：
 * - 问答对向量 id = c_ai_knowledge_qa.id（独立 id）：同 id 在 Redis 向量库是覆盖而非追加，
 *   若复用 knowledgeId 会把块向量顶掉；
 * - 行必须落库：RedisVectorStore 可能丢弃 metadata（M6），命中解析以本表 knowledge_id 为准，
 *   且重嵌/跨库迁移可从本表恢复向量，无需再调 LLM；
 * - 所有按 knowledgeId/docId 删除向量的路径必须同步删问答对向量，否则残留僵尸命中。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QaIndexService {

    private final KnowledgeQaMapper qaMapper;
    /** 库门字段写入（文档级 ACL 已回晚绑定，写入侧只写 kbId） */
    private final DocumentAclTags documentAclTags;
    /** 问答对生成管线（模型解析、并发生成、落库与向量化） */
    private final QaGenerationPipeline qaGenerationPipeline;


    /**
     * 为知识块列表生成问答对（解析/回滚/块编辑后重建用）：
     * 逐块 LLM 生成 → 落库 → 攒批向量化。单块 LLM 失败跳过继续；向量化失败抛出
     * 并补偿删除本次落库行（与解析链路"失败不残留"口径一致），由调用方计入终态描述。
     *
     * @param ownerUid 知识库创建者 uid——问答对生成跟随库主的个人默认聊天模型（User.defaultModel），
     *                 解析是异步任务没有请求身份，必须按库主显式查询，否则拿不到本人登记的模型
     * @return 成功生成的问答对条数
     */
    public int generateForBlocks(String docId, List<Knowledge> blocks, VectorStore store,
                                 java.util.function.BiConsumer<Integer, String> progress, String ownerUid) {
        return qaGenerationPipeline.generateForBlocks(docId, blocks, store, progress, ownerUid);
    }

    // ==================== 向量/行清理与恢复（供文档/块删除、迁移、重嵌调用） ====================

    /** 文档级问答对计数（knowledgeId → 条数）：知识块列表角标与统计用 */
    public Map<String, Integer> countByDoc(String docId) {
        if (docId == null || docId.isBlank()){ return Map.of(); }
        List<Map<String, Object>> rows = qaMapper.selectMaps(new QueryWrapper<KnowledgeQa>()
                .select("knowledge_id AS knowledgeId", "COUNT(*) AS cnt")
                .eq("doc_id", docId)
                .groupBy("knowledge_id"));
        Map<String, Integer> out = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Object knowledgeId = row.get("knowledgeId");
            Object cnt = row.get("cnt");
            if (knowledgeId != null && cnt instanceof Number n){ out.put(knowledgeId.toString(), n.intValue()); }
        }
        return out;
    }

    /** 单块问答对（只读排查展示；答案不参与召回） */
    public List<KnowledgeQa> listByKnowledge(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()){ return List.of(); }
        return qaMapper.selectList(new LambdaQueryWrapper<KnowledgeQa>()
                .eq(KnowledgeQa::getKnowledgeId, knowledgeId)
                .orderByAsc(KnowledgeQa::getCreateTime)
                .orderByAsc(KnowledgeQa::getId));
    }

    /** 按文档取全部问答对向量 id */
    public List<String> vectorIdsByDoc(String docId) {
        if (docId == null || docId.isBlank()){ return List.of(); }
        return qaMapper.selectList(new LambdaQueryWrapper<KnowledgeQa>()
                        .eq(KnowledgeQa::getDocId, docId).select(KnowledgeQa::getId))
                .stream().map(KnowledgeQa::getId).toList();
    }

    /** 按来源知识块取问答对向量 id */
    public List<String> vectorIdsByKnowledge(Collection<String> knowledgeIds) {
        if (knowledgeIds == null || knowledgeIds.isEmpty()){ return List.of(); }
        return qaMapper.selectList(new LambdaQueryWrapper<KnowledgeQa>()
                        .in(KnowledgeQa::getKnowledgeId, knowledgeIds).select(KnowledgeQa::getId))
                .stream().map(KnowledgeQa::getId).toList();
    }

    /** 物理删行（按文档；删除文档/回滚用） */
    public void deleteByDocPhysical(String docId) {
        if (docId == null || docId.isBlank()){ return; }
        qaMapper.delete(new LambdaQueryWrapper<KnowledgeQa>().eq(KnowledgeQa::getDocId, docId));
    }

    /** 物理删行（按来源块；增量清理 staleOld/块删除/块编辑用） */
    public void deleteByKnowledgePhysical(Collection<String> knowledgeIds) {
        if (knowledgeIds == null || knowledgeIds.isEmpty()){ return; }
        qaMapper.delete(new LambdaQueryWrapper<KnowledgeQa>().in(KnowledgeQa::getKnowledgeId, knowledgeIds));
    }

    /**
     * 从落库行恢复问答对向量（跨库迁移/按库重嵌用；不调 LLM，问法已在库）。
     * 逐批 add（embedding 批量上限与解析链路同量级），失败告警不中断（可重解析补齐）。
     *
     * @return 恢复的向量条数
     */
    public int reembedForDocs(Collection<String> docIds, VectorStore target) {
        if (docIds == null || docIds.isEmpty()){ return 0; }
        List<KnowledgeQa> rows = qaMapper.selectList(new LambdaQueryWrapper<KnowledgeQa>()
                .in(KnowledgeQa::getDocId, docIds));
        if (rows.isEmpty()){ return 0; }
        List<Document> vectors = new ArrayList<>();
        for (KnowledgeQa qa : rows) {
            Map<String, Object> md = new HashMap<>();
            md.put("docId", qa.getDocId());
            md.put("knowledgeId", qa.getKnowledgeId());
            md.put("title", qa.getQuestion());
            md.put("kind", "qa");
            documentAclTags.putKbId(md, qa.getDocId());
            vectors.add(new Document(qa.getId(), qa.getQuestion(), md));
        }
        int batchSize = 50;
        int ok = 0;
        for (int i = 0; i < vectors.size(); i += batchSize) {
            List<Document> batch = vectors.subList(i, Math.min(i + batchSize, vectors.size()));
            try {
                target.add(batch);
                ok += batch.size();
            } catch (Exception e) {
                log.warn("[FAIL-LOUD] [QA-Reembed] 问答对向量恢复失败 {}-{}（可重解析补齐）: {}",
                        i + 1, i + batch.size(), e.getMessage());
            }
        }
        return ok;
    }
}
