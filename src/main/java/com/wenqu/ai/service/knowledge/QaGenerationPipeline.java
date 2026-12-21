package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.mapper.KnowledgeQaMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeQa;
import com.wenqu.ai.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.document.DocumentAclTags;

/**
 * 问答对生成管线协作者：按块并发调 LLM 生成问答对 → 按块序落库 → 攒批向量化，
 * 向量化失败时补偿删除本次落库行。
 *
 * <p>从 {@link QaIndexService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QaGenerationPipeline {

    private final KnowledgeQaMapper qaMapper;
    private final ConfigService configService;
    /** 库门字段写入（文档级 ACL 已回晚绑定，写入侧只写 kbId） */
    private final DocumentAclTags documentAclTags;
    /** 库主个人默认聊天模型（User.defaultModel）：问答对生成不再单独配置，直接跟随之 */
    private final UserMapper userMapper;
    private final QaBlockGenerator qaBlockGenerator;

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
                                 BiConsumer<Integer, String> progress, String ownerUid) {
        // 生成用模型：跟随库主的个人默认聊天模型 User.defaultModel（解析跑在异步线程、没有请求
        // 身份，按库主 uid 显式查询——谁建库烧谁的模型）。DynamicOpenAiChatModel 的模型名必须
        // per-request 显式提供，裸调请求体会被网关 400 拒绝。
        // 未配置属功能性误配（qaEnabled 已开却没给模型），抛出走调用方既有 best-effort 可见性通道（日志/终态描述），不静默吞
        String model = resolveOwnerModel(ownerUid);
        int perChunk = Math.max(1, Math.min(5, configService.getInt("parse.qaPerChunk", 2)));
        // 逐块 LLM 调用是解析链路最长的串行尾（44 块=44 次请求）：按块并发、有界线程池（parse.qaConcurrency），
        // 结果仍按块序在调用线程落库（行/向量顺序确定、进度单调），单块失败跳过继续
        int concurrency = Math.max(1, Math.min(8, configService.getInt("parse.qaConcurrency", 4)));
        List<KnowledgeQa> rows = new ArrayList<>();
        List<Document> vectors = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(concurrency, r -> {
            Thread t = new Thread(r, "qa-gen");
            t.setDaemon(true);
            return t;
        });
        GenerationBatch batch = new GenerationBatch(docId, blocks, perChunk, model, concurrency,
                rows, vectors, progress);
        int failedBlocks;
        try {
            failedBlocks = batch.run(pool);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("问答对生成被中断", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("问答对生成异常: " + e.getCause(), e);
        } finally {
            pool.shutdownNow();
        }
        if (!vectors.isEmpty()) {
            addVectorsOrCompensate(store, vectors, rows);
        }
        int total = rows.size();
        log.info("[QA] 文档 {} 生成完成: {} 条（{} 块中 {} 块失败跳过）", docId, total, blocks.size(), failedBlocks);
        return total;
    }

    /** 按库主 uid 解析个人默认聊天模型；未配置时抛出可读错误。 */
    private String resolveOwnerModel(String ownerUid) {
        User owner = ownerUid == null || ownerUid.isBlank() ? null : userMapper.selectById(ownerUid);
        String model = owner == null || owner.getDefaultModel() == null ? "" : owner.getDefaultModel().trim();
        if (model.isEmpty()) {
            throw new IllegalStateException("未配置问答对生成模型：问答对生成跟随知识库主的个人默认聊天模型，"
                    + "请其在「个人设置 → 默认模型」设置默认聊天模型，QA 生成跳过");
        }
        return model;
    }

    /** 一次文档问答对生成的批次状态（文档、块列表、并发参数与落库/向量收集桶）。 */
    private final class GenerationBatch {
        private final String docId;
        private final List<Knowledge> blocks;
        private final int perChunk;
        private final String model;
        private final int concurrency;
        private final List<KnowledgeQa> rows;
        private final List<Document> vectors;
        private final BiConsumer<Integer, String> progress;

        private GenerationBatch(String docId, List<Knowledge> blocks, int perChunk, String model,
                                int concurrency, List<KnowledgeQa> rows, List<Document> vectors,
                                BiConsumer<Integer, String> progress) {
            this.docId = docId;
            this.blocks = blocks;
            this.perChunk = perChunk;
            this.model = model;
            this.concurrency = concurrency;
            this.rows = rows;
            this.vectors = vectors;
            this.progress = progress;
        }

        /** 分批提交并回收生成任务，返回失败块数；结果按块序落库以保证行/向量顺序确定。 */
        private int run(ExecutorService pool) throws InterruptedException, ExecutionException {
            int failedBlocks = 0;
            int blockCount = blocks.size();
            for (int start = 0; start < blockCount; start += concurrency) {
                int end = Math.min(start + concurrency, blockCount);
                List<Callable<BlockQa>> tasks = buildTasks(start, end);
                List<Future<BlockQa>> results = pool.invokeAll(tasks);
                for (Future<BlockQa> f : results) {
                    failedBlocks += collectBlockResult(f.get());
                }
                if (progress != null) {
                    progress.accept(end * 100 / Math.max(1, blockCount), "问答对 " + end + "/" + blockCount);
                }
            }
            return failedBlocks;
        }

        /** 为一组块构造并发生成任务（单块失败只记日志并标记 failed，不中断整批）。 */
        private List<Callable<BlockQa>> buildTasks(int start, int end) {
            List<Callable<BlockQa>> tasks = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                Knowledge k = blocks.get(i);
                final int index = i;
                tasks.add(() -> {
                    try {
                        return new BlockQa(index, qaBlockGenerator.generate(k, perChunk, model), false);
                    } catch (Exception e) {
                        log.warn("[QA] 块 {} 生成失败（跳过）: {}", k.getId(), e.getMessage());
                        return new BlockQa(index, null, true);
                    }
                });
            }
            return tasks;
        }

        /** 回收单块结果：失败返回 1；成功则按问答对逐条落库并入向量批。 */
        private int collectBlockResult(BlockQa done) {
            if (done.failed()) {
                return 1;
            }
            Knowledge k = blocks.get(done.index());
            for (String[] qa : done.pairs()) {
                appendPair(k, qa);
            }
            return 0;
        }

        /** 单条问答对落库并构造对应向量文档。 */
        private void appendPair(Knowledge k, String[] qa) {
            KnowledgeQa row = new KnowledgeQa();
            row.setDocId(docId);
            row.setKnowledgeId(k.getId());
            row.setQuestion(qa[0]);
            row.setAnswer(qa[1]);
            qaMapper.insert(row);
            rows.add(row);
            Map<String, Object> md = new HashMap<>();
            md.put("docId", docId);
            md.put("knowledgeId", k.getId());
            md.put("title", row.getQuestion());
            md.put("kind", "qa");
            documentAclTags.putKbId(md, docId);
            vectors.add(new Document(row.getId(), row.getQuestion(), md));
        }
    }

    /** 批量写入向量；失败时补偿删除本次落库行并抛出（失败不残留的语义）。 */
    private void addVectorsOrCompensate(VectorStore store, List<Document> vectors, List<KnowledgeQa> rows) {
        try {
            store.add(vectors);
        } catch (Exception e) {
            // 补偿：向量写不进去的行是死数据（召回只认向量），删行后抛出让调用方显式标记
            try {
                qaMapper.deleteBatchIds(rows.stream().map(KnowledgeQa::getId).toList());
            } catch (Exception ex) {
                log.warn("[QA] 向量化失败后补偿删行也失败（残留 {} 行，下次重解析清理）: {}",
                        rows.size(), ex.getMessage());
            }
            throw new IllegalStateException("QA 向量化失败: " + e.getMessage(), e);
        }
    }

    /** 单块生成结果（index 保留块序；failed=true 表示该块生成失败已跳过） */
    private record BlockQa(int index, List<String[]> pairs, boolean failed) {}
}
