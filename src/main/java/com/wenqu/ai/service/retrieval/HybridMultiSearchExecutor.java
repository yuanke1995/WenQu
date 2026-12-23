package com.wenqu.ai.service.retrieval;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.thread.ManagedPools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 多路并行检索执行器：子查询并行调用检索入口、按 knowledgeId 合并去重并做多路共识加分。
 * 从 {@link HybridRetrievalService} 拆出，线程池生命周期与参数覆盖/身份快照重放集中在本类。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HybridMultiSearchExecutor {

    private final ConfigService configService;

    /** 多路检索入口（由检索服务注入，避免反向依赖形成环） */
    @FunctionalInterface
    public interface SearchInvoker {
        List<HybridRetrievalService.Hit> search(String query, HybridRetrievalService.RetrievalDiag diag,
                Collection<String> kbIds, boolean adaptiveTopK, RetrievalFilter filter);
    }

    /**
     * 多路并行检索线程池（daemon，供深度思考多路检索用）。线程数随 chat.pipelineThreads 联动
     * （searchMulti 入口对齐）：深度思考每轮最多并行 maxSubQueries 路，固定 4 线程在百级并发下
     * 让多路检索退化成串行、整段撞 8s 总超时后只保留首路——多路召回名存实亡
     */
    private final ThreadPoolExecutor multiSearchPool = ManagedPools.register("multi-search",
            new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "multi-search");
        t.setDaemon(true);
        return t;
    }));

    /** 与 chat.pipelineThreads 对齐（每次多路检索前校一次，int 比较开销可忽略）：单路检索是
     *  亚秒~秒级任务，给流水线同等并发即可让 N 路 × M 轮的任务波次摊平 */
    private void syncMultiSearchSize() {
        int n = Math.max(4, configService.getInt("chat.pipelineThreads", 32));
        if (n == multiSearchPool.getCorePoolSize()){ return; }
        multiSearchPool.setMaximumPoolSize(Math.max(multiSearchPool.getMaximumPoolSize(), n));
        multiSearchPool.setCorePoolSize(n);
        multiSearchPool.setMaximumPoolSize(n);
    }

    @PreDestroy
    void shutdownMultiSearch() {
        multiSearchPool.shutdownNow();
    }

    /** 多路检索请求包：子查询、诊断、库范围、补采开关与过滤条件。 */
    public record SearchSpec(List<String> queries, HybridRetrievalService.RetrievalDiag diag,
                             Collection<String> kbIds, boolean adaptiveTopK, RetrievalFilter filter) {
    }

    /**
     * 多路并行检索（qs 已去空/去重且至少 2 路）：并行调用检索，按 knowledgeId 合并去重保留最高分，
     * 并行总超时 8s（超时用已完成结果），失败降级首路。
     */
    public List<HybridRetrievalService.Hit> searchMulti(SearchSpec spec, SearchInvoker invoker) {
        List<String> qs = spec.queries();
        HybridRetrievalService.RetrievalDiag diag = spec.diag();
        Collection<String> kbIds = spec.kbIds();
        boolean adaptiveTopK = spec.adaptiveTopK();
        RetrievalFilter rf = spec.filter();
        syncMultiSearchSize();
        try {
            // 本轮参数覆盖（全局 < 知识库 < 智能体的合并结果）：ThreadLocal 不随任务提交跨线程继承，
            // 必须在提交前取快照、在子线程内重放；否则多路并行检索静默退化为全局配置（库级/智能体级策略全丢）
            Map<String, String> runOverrides = configService.currentOverrides();
            // 身份同理不跨线程：RequestUser 是裸 ThreadLocal，池线程里 loadVisibleKbIds 按 SYSTEM 判定
            // → 私有/部门共享库静默搜不到（评测基线与单路口径不一致的根源）。发起线程取快照、
            // 子线程 callAs 重放；调用线程没装载身份时重放的就是 SYSTEM，与现状等价、不会更差
            RequestUser.Snapshot identity = RequestUser.snapshot();
            // 多路是否开补采：按「路数 × 补采倍数」的总 KNN 成本设闸。
            // 补采只补 1 次但 topK 最高放大到 MAX_TOPK_CAP(=60)，即单路最坏 2 倍 KNN；
            // N 路并行时总成本是 N×2 倍，而 multiSearchPool 只有 4 线程——4 路开补采等于把
            // 向量路 KNN 打满 8 倍，超时风险陡增。故按路数收敛：≤2 路开（成本可控且收益最大，
            // 拆子问题本就为多样性），≥3 路不开（此时归并后的多路共识与多样性收益已能覆盖名额损失）。
            boolean multiSupplement = adaptiveTopK && qs.size() <= 2;
            List<CompletableFuture<List<HybridRetrievalService.Hit>>> futures = qs.stream()
                    .map(q -> CompletableFuture.supplyAsync(
                            () -> RequestUser.callAs(identity, () ->
                                    runWithOverrides(runOverrides,
                                            () -> invoker.search(q, diag, kbIds, multiSupplement, rf))),
                            multiSearchPool))
                    .toList();
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                    .get(configService.getInt("retrieval.searchTimeoutMs", 8000), TimeUnit.MILLISECONDS);
            // 合并：同一 knowledgeId 保留 score 最高者（跨 query 分数同体系可直接 max），
            // 并统计每块被几个子查询命中——多路共识是强相关信号：只被一路命中的块可能是某次
            // 改写的偶然召回，而多路都命中说明该块与问题的多个侧面都相关。
            // 多路共识加分沿用与评测共用的常量。
            double consensusBonus = ConfigDefaults.RETRIEVAL_MULTI_CONSENSUS_BONUS;
            Map<String, HybridRetrievalService.Hit> merged = new LinkedHashMap<>();
            Map<String, Integer> hitByQueries = new HashMap<>();
            for (CompletableFuture<List<HybridRetrievalService.Hit>> f : futures) {
                List<HybridRetrievalService.Hit> hits = f.isDone() ? f.getNow(List.of()) : List.of();
                for (HybridRetrievalService.Hit h : hits) {
                    hitByQueries.merge(h.knowledgeId(), 1, Integer::sum);
                    merged.merge(h.knowledgeId(), h, (a, b) -> a.score() >= b.score() ? a : b);
                }
            }
            List<HybridRetrievalService.Hit> result = new ArrayList<>(merged.values());
            if (consensusBonus > 0) {
                applyConsensusBonus(result, hitByQueries, consensusBonus);
            }
            result.sort((a, b) -> Double.compare(b.score(), a.score()));
            return result;
        } catch (Exception e) {
            // fail-loud：多路检索超时/失败，降级首路（不再静默）
            if (diag != null){ diag.multiTimeout(); }
            log.warn("[FAIL-LOUD] 多路检索超时/失败，降级首路: {}", e.getMessage());
            return invoker.search(qs.get(0), diag, kbIds, false, rf);
        }
    }

    /** 加成 = (命中路数-1) × bonus，封顶 2×bonus（3 路以上不再增长，防极端放大挤掉高分块） */
    private void applyConsensusBonus(List<HybridRetrievalService.Hit> result,
                                     Map<String, Integer> hitByQueries, double consensusBonus) {
        for (int i = 0; i < result.size(); i++) {
            HybridRetrievalService.Hit h = result.get(i);
            int count = hitByQueries.getOrDefault(h.knowledgeId(), 1);
            if (count >= 2) {
                double bonus = Math.min(count - 1, 2) * consensusBonus;
                result.set(i, new HybridRetrievalService.Hit(h.knowledgeId(), h.docId(), h.title(), h.content(),
                        h.images(), h.score() + bonus, h.chunkIndex(), h.titlePath(),
                        h.rerankScore(), h.kbId()));
                log.debug("[RAG] 多路共识加分: kid={} 命中路数={} bonus={}", h.knowledgeId(), count, bonus);
            }
        }
    }

    /**
     * 在子线程内重放本轮参数覆盖后执行检索。
     * <p>覆盖值取自调用线程的快照（{@link ConfigService#currentOverrides()}），子线程用完必须清：
     * multiSearchPool 是复用池，残留会让下一轮请求继承上一轮的库/智能体检索策略。
     */
    private List<HybridRetrievalService.Hit> runWithOverrides(Map<String, String> overrides,
                                                              Supplier<List<HybridRetrievalService.Hit>> task) {
        if (overrides == null || overrides.isEmpty()){ return task.get(); }
        configService.putOverrides(overrides);
        try {
            return task.get();
        } finally {
            configService.clearOverride();
        }
    }
}
