package com.wenqu.ai.service.knowledge;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.GraphExtractMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.GraphExtract;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.model.ModelRegistryService;
import lombok.extern.slf4j.Slf4j;

/**
 * GraphRAG 文档抽取协作者：选库级/库主默认抽取模型、按块哈希增量 + 对账清理、批量调 LLM 抽三元组并记账本。
 *
 * <p>从 {@link GraphRagService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class GraphRagExtractor {

    private final GraphExtractMapper extractMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final UserMapper userMapper;
    private final ModelRegistryService modelRegistryService;
    private final ChatClient chatClient;
    private final GraphRagEntityWriter entityWriter;

    public GraphRagExtractor(GraphExtractMapper extractMapper, KnowledgeMapper knowledgeMapper,
                             KnowledgeBaseMapper kbMapper, UserMapper userMapper,
                             ModelRegistryService modelRegistryService, ChatClient chatClient,
                             GraphRagEntityWriter entityWriter) {
        this.extractMapper = extractMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.kbMapper = kbMapper;
        this.userMapper = userMapper;
        this.modelRegistryService = modelRegistryService;
        this.chatClient = chatClient;
        this.entityWriter = entityWriter;
    }

    /**
     * 单文档抽取（对账式）：块在账本且哈希一致 → 跳过；块消失 → 连带清三元组；新/变更块 → 批抽。
     *
     * @return 本次新抽出的三元组条数
     */
    int extractDoc(String docId, String kbId, String uid, String role) {
        String[] model = resolveModel(kbId, uid, role);
        String modelRef = model[0];
        List<Knowledge> chunks = knowledgeMapper.selectList(new LambdaQueryWrapper<Knowledge>()
                .eq(Knowledge::getDocId, docId).orderByAsc(Knowledge::getChunkIndex));
        Map<String, GraphExtract> account = new HashMap<>();
        extractMapper.selectList(new LambdaQueryWrapper<GraphExtract>().eq(GraphExtract::getDocId, docId))
                .forEach(r -> account.put(r.getChunkId(), r));
        Set<String> aliveChunkIds = chunks.stream().map(Knowledge::getId).collect(Collectors.toSet());
        cleanupVanishedChunks(account, aliveChunkIds);
        int maxPerChunk = Math.max(1, ConfigDefaults.GRAPHRAG_MAX_TRIPLES_PER_CHUNK);
        int batchChunks = Math.max(1, ConfigDefaults.GRAPHRAG_BATCH_CHUNKS);
        int extracted = 0;
        List<Knowledge> batch = new ArrayList<>();
        for (Knowledge chunk : chunks) {
            if (unchanged(chunk, account.get(chunk.getId()))){ continue; }
            batch.add(chunk);
            if (batch.size() >= batchChunks) {
                extracted += extractBatch(kbId, batch, modelRef, maxPerChunk);
                batch = new ArrayList<>();
            }
        }
        if (!batch.isEmpty()) {
            extracted += extractBatch(kbId, batch, modelRef, maxPerChunk);
        }
        return extracted;
    }

    /** 抽取模型解析与判权，返回 [modelRef]。 */
    private String[] resolveModel(String kbId, String uid, String role) {
        // 抽取模型：库级绑定优先（知识库编辑里选择，归库主），空则回落**库主的个人默认聊天模型**
        // User.defaultModel（配置引导必配项②：异步抽取线程没有请求身份，按库主 uid 显式查询）。
        // 判权主体一律按**库主**：抽取跑在异步线程、没有请求身份，谁建库烧谁的模型。
        KnowledgeBase kb = kbMapper.selectById(kbId);
        String kbRef = kb == null || kb.getGraphModelRef() == null ? "" : kb.getGraphModelRef().trim();
        String principalUid = kb != null && kb.getCreatedBy() != null && !kb.getCreatedBy().isBlank()
                ? kb.getCreatedBy() : uid;
        String modelRef = kbRef;
        String modelSource = "库级绑定";
        if (modelRef.isEmpty()) {
            User owner = userMapper.selectById(principalUid);
            modelRef = owner == null || owner.getDefaultModel() == null ? "" : owner.getDefaultModel().trim();
            modelSource = "库主默认聊天模型";
        }
        if (modelRef.isEmpty()) {
            throw new BizException("未配置 GraphRAG 抽取模型：请在知识库编辑里选择抽取模型"
                    + "（或由库主在个人设置里设置默认聊天模型），抽取跳过");
        }
        log.info("[GRAPH] 抽取模型 kb={} model={} 来源={}", kbId, modelRef, modelSource);
        modelRegistryService.assertUsable(modelRef, principalUid, role);
        return new String[]{modelRef};
    }

    /** 对账清理：块已消失（被重建删掉）→ 连带清抽取记录与三元组。 */
    private void cleanupVanishedChunks(Map<String, GraphExtract> account, Set<String> aliveChunkIds) {
        // 对账清理：块已消失（被重建删掉）→ 连带清抽取记录与三元组
        for (GraphExtract r : account.values()) {
            if (!aliveChunkIds.contains(r.getChunkId())) {
                extractMapper.deleteById(r.getId());
                entityWriter.deleteTriplesByChunk(r.getChunkId());
            }
        }
    }

    /** 哈希一致：已抽过，跳过（增量核心）。 */
    private static boolean unchanged(Knowledge chunk, GraphExtract prev) {
        return prev != null && chunk.getContentHash() != null
                && chunk.getContentHash().equals(prev.getContentHash());
    }

    /** 一批（若干块）合并抽取：单块失败整批记 failed（不重试），账本照记（哈希相同不再白烧） */
    private int extractBatch(String kbId, List<Knowledge> batch, String modelRef, int maxPerChunk) {
        String prompt = buildPrompt(batch, maxPerChunk);
        int triples = 0;
        String answer = callModel(kbId, prompt, modelRef);
        boolean ok = answer != null;
        if (ok) {
            List<GraphRagService.RawTriple> raw = GraphRagTripleCodec.parseTriples(answer, batch.size(), maxPerChunk);
            for (GraphRagService.RawTriple t : raw) {
                if (t.chunkIndex() < 1 || t.chunkIndex() > batch.size()){ continue; }
                Knowledge src = batch.get(t.chunkIndex() - 1);
                if (entityWriter.saveTriple(kbId, src, t)){ triples++; }
            }
        }
        recordExtractLedger(batch, ok, triples);
        return ok ? triples : 0;
    }

    /** 拼批量抽取 prompt（每块正文截断 1200 字）。 */
    private static String buildPrompt(List<Knowledge> batch, int maxPerChunk) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("从下面的知识库片段中抽取「主体-关系-客体」三元组。规则：\n")
                .append("1. 只抽取原文明确陈述的事实关系，禁止推断、补全或使用外部知识；\n")
                .append("2. 每个片段最多 ").append(maxPerChunk).append(" 条；没有可抽取的关系就输出空数组；\n")
                .append("3. 主体/客体是简短实体名（公司/人名/地名/产品/条款编号等），关系是一个短语（如 母公司、位于、成立于、适用范围）；\n")
                .append("4. 同时给出主体/客体类型 st/ot，只能从「人物/机构/法规/概念/产品/地点/时间/其他」中选，无法判断用「其他」；\n")
                .append("5. 严格输出 JSON 数组，不要输出任何其它文字：")
                .append("[{\"chunk\":片段序号,\"s\":\"主体\",\"st\":\"机构\",\"p\":\"关系\",\"o\":\"客体\",\"ot\":\"概念\"}]\n\n");
        for (int i = 0; i < batch.size(); i++) {
            Knowledge c = batch.get(i);
            String content = c.getContent() == null ? "" : c.getContent();
            if (content.length() > 1200){ content = content.substring(0, 1200); }
            prompt.append("【片段 ").append(i + 1).append("】标题：").append(c.getTitle() == null ? "" : c.getTitle())
                    .append("\n").append(content).append("\n\n");
        }
        return prompt.toString();
    }

    /** 调 LLM；调用失败返回 null（调用方按整批失败记账）。 */
    private String callModel(String kbId, String prompt, String modelRef) {
        try {
            var resp = chatClient.prompt()
                    .user(prompt)
                    .options(OpenAiChatOptions.builder()
                            .model(modelRef)
                            .internalToolExecutionEnabled(false)
                            .build())
                    .call()
                    .chatResponse();
            return resp == null || resp.getResult() == null || resp.getResult().getOutput() == null
                    ? "" : resp.getResult().getOutput().getText();
        } catch (Exception e) {
            log.warn("[GRAPH] 批抽取 LLM 调用失败（kb={}）: {}", kbId, e.getMessage());
            return null;
        }
    }

    /** 账本：每块一行（uk_chunk；变更块先删后写） */
    private void recordExtractLedger(List<Knowledge> batch, boolean ok, int triples) {
        // 账本：每块一行（uk_chunk；变更块先删后写）
        for (Knowledge c : batch) {
            GraphExtract prev = extractMapper.selectOne(new LambdaQueryWrapper<GraphExtract>()
                    .eq(GraphExtract::getChunkId, c.getId()).last("LIMIT 1"));
            if (prev != null){ extractMapper.deleteById(prev.getId()); }
            GraphExtract rec = new GraphExtract();
            rec.setId(UUID.randomUUID().toString());
            rec.setDocId(c.getDocId());
            rec.setChunkId(c.getId());
            rec.setContentHash(c.getContentHash() == null ? "" : c.getContentHash());
            rec.setStatus(ok ? "done" : "failed");
            rec.setTripleCount(ok ? triples : 0);
            rec.setCreatedAt(LocalDateTime.now());
            try {
                extractMapper.insert(rec);
            } catch (DuplicateKeyException dup) {
                log.debug("[GRAPH] 抽取记录已存在，跳过重复写入: doc={} chunk={}", c.getDocId(), c.getId());
            }
        }
    }
}
