package com.wenqu.ai.service.eval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalCase;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalSet;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.Revalidated;
import com.wenqu.ai.vo.eval.EvalCaseMutationVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 检索评估集目录与存活校验支撑：生成、读取、期望块存在性、弃用块集合。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，保持 DB 读口径与日志一致。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetrievalEvalCatalogSupport {

    private final RetrievalEvalCatalogService catalogService;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;

    /** 从历史问答回放生成评估集（落 DB，按版本演进）。 */
    EvalSet generate(int maxCases) {
        catalogService.generate(maxCases, null);
        return load();
    }

    /** 读取当前评估集（DB 首版；无评估集返回空集）。 */
    EvalSet load() {
        try {
            var set = catalogService.activeSet(null);
            if (set == null){ return new EvalSet(1, "", List.of(), 0); }
            List<EvalCase> cases = catalogService.casesOf(set.getId(), 1).stream()
                    .filter(c -> c.getNeedsReview() != null && Integer.valueOf(0).equals(c.getNeedsReview()))
                    .map(c -> new EvalCase(c.getId(), c.getQuestion(),
                            catalogService.parseIds(c.getExpectedKnowledgeIds()), c.getNote(),
                            c.getAnswerability(), c.getExpectedAction(),
                            RetrievalEvalGoldenValidator.relevanceOf(c.getQrelsJson(),
                                    catalogService.parseIds(c.getExpectedKnowledgeIds()))))
                    .toList();
            String generatedAt = set.getGeneratedAt() == null ? ""
                    : set.getGeneratedAt().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            return new EvalSet(set.getVersion() == null ? 1 : set.getVersion(), generatedAt, cases,
                    set.getStaleExpected() == null ? 0 : set.getStaleExpected());
        } catch (Exception e) {
            log.warn("[Eval] 评估集读取失败: {}", e.getMessage());
            return new EvalSet(1, "", List.of(), 0);
        }
    }

    /** 差评回流：追加单条用例（DB，按问题去重）。 */
    EvalCaseMutationVo addCase(String question, List<String> knowledgeIds) {
        return catalogService.addCase(question, knowledgeIds);
    }

    /** 批量查询仍存在的知识块 ID（评估集期望标签的存在性校验，分批避免 IN 列表过大） */
    private Set<String> loadExistingKnowledgeIds(Set<String> ids) {
        Set<String> existing = new HashSet<>();
        if (ids == null || ids.isEmpty()){ return existing; }
        List<String> all = new ArrayList<>(ids);
        for (int i = 0; i < all.size(); i += 500) {
            List<String> batch = all.subList(i, Math.min(i + 500, all.size()));
            try {
                knowledgeMapper.selectBatchIds(batch).forEach(k -> existing.add(k.getId()));
            } catch (Exception e) {
                log.warn("[Eval] 知识块存在性校验失败: {}", e.getMessage());
            }
        }
        return existing;
    }

    /**
     * 评估回放的期望块存活校验（与 generate 时口径一致）：文档删除/重解析后旧 ID 失效，
     * 若不剔除会让 recall 永久 <1 被误报"下滑"。失效标签剔除、全失效的 case 跳过不参与指标。
     * 校验整体异常时回退原始列表（宁多跑不丢样本）。
     */
    Revalidated revalidateExpected(List<EvalCase> cases) {
        int stale = 0;
        int skipped = 0;
        try {
            List<EvalCase> validCases = new ArrayList<>();
            Set<String> allExpected = cases.stream()
                    .flatMap(c -> c.expectedKnowledgeIds().stream())
                    .collect(Collectors.toSet());
            Set<String> existing = loadExistingKnowledgeIds(allExpected);
            for (EvalCase c : cases) {
                if (c.expectedKnowledgeIds().isEmpty()) {
                    validCases.add(c); // 无期望标签的 case 正常参与（不约束 recall）
                    continue;
                }
                List<String> valid = c.expectedKnowledgeIds().stream()
                        .filter(existing::contains).distinct().toList();
                stale += c.expectedKnowledgeIds().size() - valid.size();
                if (valid.isEmpty()) {
                    skipped++;
                    continue;
                }
                validCases.add(new EvalCase(c.id(), c.question(), valid, c.note(),
                        c.answerability(), c.expectedAction(), c.relevance()));
            }
            return new Revalidated(validCases, stale, skipped);
        } catch (Exception e) {
            log.warn("[Eval] 回放存活校验失败，按原始评估集执行: {}", e.getMessage());
            return new Revalidated(new ArrayList<>(cases), 0, 0);
        }
    }

    /** 已弃用文档（status=1）的知识块 ID 集合 */
    Set<String> loadDeprecatedKnowledgeIds() {
        try {
            List<AiDocument> deprecated = documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                    .eq(AiDocument::getStatus, 1));
            if (deprecated.isEmpty()){ return Set.of(); }
            List<String> docIds = deprecated.stream().map(AiDocument::getId).toList();
            List<Knowledge> ks = knowledgeMapper.selectList(new LambdaQueryWrapper<Knowledge>()
                    .in(Knowledge::getDocId, docIds));
            return ks.stream().map(Knowledge::getId).collect(Collectors.toSet());
        } catch (Exception e) {
            log.warn("[Eval] 弃用知识块加载失败: {}", e.getMessage());
            return Set.of();
        }
    }
}
