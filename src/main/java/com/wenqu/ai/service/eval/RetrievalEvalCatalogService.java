package com.wenqu.ai.service.eval;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.RetrievalEvalCaseMapper;
import com.wenqu.ai.mapper.RetrievalEvalSetMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalSet;
import com.wenqu.ai.vo.eval.EvalCaseMutationVo;
import com.wenqu.ai.vo.eval.EvalCaseRowVo;
import com.wenqu.ai.vo.eval.EvalExpectedTitleVo;
import com.wenqu.ai.vo.eval.EvalExportCaseVo;
import com.wenqu.ai.vo.eval.EvalExportCasesVo;
import com.wenqu.ai.vo.eval.EvalGenerateResultVo;
import com.wenqu.ai.vo.eval.EvalRegressionItemVo;
import com.wenqu.ai.vo.eval.EvalSetDetailVo;
import com.wenqu.ai.vo.eval.EvalSetVo;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 检索评估集与用例的持久化目录。
 * <p>评估集从「本地 JSON 文件」升级为数据库资产：每次生成产生新版本，用例可增删改、
 * 导入导出、人工确认；运行只引用版本快照，不再受部署目录/容器重建影响。
 */
@Slf4j
@Service
public class RetrievalEvalCatalogService {

    /** 回归集标记：作为保留标签写入 tags，用例筛选与分群都复用这一口径。 */
    public static final String REGRESSION_TAG = "回归";

    private final RetrievalEvalSetMapper setMapper;
    private final RetrievalEvalCaseMapper caseMapper;
    private final MessageMapper messageMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;

    public RetrievalEvalCatalogService(RetrievalEvalSetMapper setMapper,
                                       RetrievalEvalCaseMapper caseMapper,
                                       MessageMapper messageMapper,
                                       KnowledgeMapper knowledgeMapper,
                                       AiDocumentMapper documentMapper) {
        this.setMapper = setMapper;
        this.caseMapper = caseMapper;
        this.messageMapper = messageMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.documentMapper = documentMapper;
    }

    // ==================== 评估集 ====================

    /** 当前作用域的最新评估集；scopeKbId 为空表示全库评估集。 */
    public RetrievalEvalSet activeSet(String scopeKbId) {
        LambdaQueryWrapper<RetrievalEvalSet> qw = new LambdaQueryWrapper<>();
        if (scopeKbId == null || scopeKbId.isBlank()) {
            qw.isNull(RetrievalEvalSet::getScopeKbId);
        } else {
            qw.eq(RetrievalEvalSet::getScopeKbId, scopeKbId);
        }
        qw.orderByDesc(RetrievalEvalSet::getCreateTime).last("LIMIT 1");
        return setMapper.selectOne(qw);
    }

    public List<RetrievalEvalSet> listSets() {
        return setMapper.selectList(new LambdaQueryWrapper<RetrievalEvalSet>()
                .orderByDesc(RetrievalEvalSet::getCreateTime));
    }

    public List<RetrievalEvalCase> casesOf(String setId, Integer enabled) {
        if (setId == null || setId.isBlank()){ return List.of(); }
        LambdaQueryWrapper<RetrievalEvalCase> qw = new LambdaQueryWrapper<RetrievalEvalCase>()
                .eq(RetrievalEvalCase::getSetId, setId)
                .orderByAsc(RetrievalEvalCase::getCreateTime);
        if (enabled != null){ qw.eq(RetrievalEvalCase::getEnabled, enabled); }
        return caseMapper.selectList(qw);
    }

    /** 评估集详情：用例 + 期望块标题 + 失效标签 + 质量分。 */
    public EvalSetDetailVo detail(RetrievalEvalSet set, boolean withCases) {
        if (set == null) {
            return new EvalSetDetailVo(null, List.of(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        List<RetrievalEvalCase> cases = casesOf(set.getId(), null);
        Set<String> allExpected = new HashSet<>();
        for (RetrievalEvalCase c : cases){ allExpected.addAll(parseIds(c.getExpectedKnowledgeIds())); }
        Set<String> existing = loadExistingKnowledgeIds(allExpected);
        int stale = 0;
        int verified = 0;
        int confirmed = 0;
        int runnable = 0;
        int evaluable = 0;
        int withExpected = 0;
        for (RetrievalEvalCase c : cases) {
            if (c.getHumanVerified() != null && c.getHumanVerified() == 1){ verified++; }
            if (isConfirmed(c)){ confirmed++; }
            if (RetrievalEvalCasePolicy.isRunnable(c)){ runnable++; }
            if (RetrievalEvalCasePolicy.isEvaluable(c)){ evaluable++; }
            List<String> ids = parseIds(c.getExpectedKnowledgeIds());
            if (!ids.isEmpty()){ withExpected++; }
            stale += (int) ids.stream().filter(id -> !existing.contains(id)).count();
        }
        return new EvalSetDetailVo(
                EvalSetVo.from(set),
                withCases ? caseRows(cases, null) : null,
                cases.size(),
                verified,
                confirmed,
                runnable,
                evaluable,
                Math.max(0, cases.size() - confirmed),
                Math.max(0, cases.size() - verified),
                withExpected,
                stale,
                RetrievalEvalMetrics.qualityScore(cases.size(), verified, withExpected, stale));
    }

    /** 用例行（联表标题、失效标记、质量标记）。 */
    public List<EvalCaseRowVo> caseRows(List<RetrievalEvalCase> cases, Map<String, Map<String, Object>> lastMetrics) {
        Map<String, String> titles = new HashMap<>();
        Map<String, String> docNames = new HashMap<>();
        Set<String> kbIds = new LinkedHashSet<>();
        Set<String> docIds = new LinkedHashSet<>();
        for (RetrievalEvalCase c : cases) {
            kbIds.addAll(parseIds(c.getExpectedKnowledgeIds()));
            docIds.addAll(parseIds(c.getExpectedDocIds()));
        }
        fillTitles(kbIds, docIds, titles, docNames);
        Set<String> existing = loadExistingKnowledgeIds(kbIds);

        List<EvalCaseRowVo> out = new ArrayList<>();
        for (RetrievalEvalCase c : cases) {
            Map<String, Object> lm = lastMetrics == null ? null : lastMetrics.get(c.getId());
            out.add(toCaseRow(c, existing, titles, docNames, lm));
        }
        return out;
    }

    private EvalCaseRowVo toCaseRow(RetrievalEvalCase c, Set<String> existing,
                                    Map<String, String> titles, Map<String, String> docNames,
                                    Map<String, Object> lastMetrics) {
        List<String> expected = parseIds(c.getExpectedKnowledgeIds());
        List<String> expectedDocs = parseIds(c.getExpectedDocIds());
        List<String> stale = expected.stream().filter(id -> !existing.contains(id)).toList();
        List<EvalExpectedTitleVo> expectedTitles = expectedTitlesOf(expected, expectedDocs, titles, docNames);
        return new EvalCaseRowVo(
                c.getId(),
                c.getSetId(),
                c.getQuestion(),
                expected,
                expectedDocs,
                expectedTitles,
                stale,
                c.getNote(),
                parseIds(c.getTags()),
                c.getSource(),
                c.getHumanVerified(),
                orDefault(c.getAnswerability(), "answerable_in_scope"),
                orDefault(c.getExpectedAction(), "answer"),
                parseObjects(c.getQrelsJson()),
                parseIds(c.getGoldFacts()),
                c.getViewerPolicy(),
                needsReviewOf(c),
                c.getEnabled(),
                rowStatus(stale, c),
                c.getCreateTime(),
                recall5Of(lastMetrics),
                firstRankOf(lastMetrics));
    }

    private static List<EvalExpectedTitleVo> expectedTitlesOf(List<String> expected, List<String> expectedDocs,
                                                              Map<String, String> titles,
                                                              Map<String, String> docNames) {
        List<EvalExpectedTitleVo> expectedTitles = new ArrayList<>();
        for (String id : expected) {
            expectedTitles.add(new EvalExpectedTitleVo(id,
                    titles.getOrDefault(id, "（已失效）"), null, !titles.containsKey(id)));
        }
        for (String id : expectedDocs) {
            expectedTitles.add(new EvalExpectedTitleVo(id,
                    docNames.getOrDefault(id, "（已失效）"), true, !docNames.containsKey(id)));
        }
        return expectedTitles;
    }

    private static String orDefault(String value, String fallback) {
        return value == null ? fallback : value;
    }

    private String rowStatus(List<String> stale, RetrievalEvalCase c) {
        if (!stale.isEmpty()){ return "stale"; }
        return isConfirmed(c) ? "verified" : "unverified";
    }

    private static Double recall5Of(Map<String, Object> metrics) {
        if (metrics == null){ return null; }
        Object value = metrics.get("recall5");
        return value instanceof Number n ? n.doubleValue() : null;
    }

    private static Integer firstRankOf(Map<String, Object> metrics) {
        if (metrics == null){ return null; }
        Object value = metrics.get("firstRank");
        return value instanceof Number n ? n.intValue() : null;
    }

    // ==================== 生成 / 导入 ====================

    /** 从历史问答回放生成新版本评估集；scopeKbId 非空时只保留该库的期望块。 */
    public synchronized EvalGenerateResultVo generate(int maxCases, String scopeKbId) {
        int limit = Math.min(Math.max(1, maxCases), 500);
        int version = nextVersion(scopeKbId);
        List<Message> assistants = assistantsForScope(limit, scopeKbId);
        Map<String, List<Message>> bySession = userMessagesBySession(assistants);
        Set<String> existing = loadExistingKnowledgeIds(candidateKnowledgeIds(assistants));
        Set<String> inScope = scopeKbId == null
            || scopeKbId.isBlank() ? existing : knowledgeIdsOfKb(existing, scopeKbId);
        GeneratedCases generated = generateCases(assistants, bySession, existing, inScope);
        List<RetrievalEvalCase> cases = generated.cases();
        int stale = generated.stale();
        RetrievalEvalSet set = createSet(version, scopeKbId, "generated", stale);
        for (RetrievalEvalCase c : cases) {
            c.setSetId(set.getId());
            caseMapper.insert(c);
        }
        log.info("[Eval] 评估集生成 v{}（{} 条，取自 {} 条引用消息，剔除失效/越界 {} 个）",
                version, cases.size(), assistants.size(), stale);
        EvalSetDetailVo d = detail(set, true);
        return new EvalGenerateResultVo(d.set(), d.cases(), d.caseCount(), d.verifiedCount(), d.confirmedCount(),
                d.runnableCount(), d.evaluableCount(), d.reviewCount(), d.weakCount(), d.withExpectedCount(),
                stale, d.qualityScore(), cases.size(), assistants.size(),
                set.getVersion(), set.getGeneratedAt(), set.getSource());
    }

    private List<Message> assistantsForScope(int limit, String scopeKbId) {
        List<Message> assistants = messageMapper.selectList(assistantQuery(limit));
        if (scopeKbId == null || scopeKbId.isBlank()){ return assistants; }
        // 单库回放先按目标库筛引用消息，再放开候选窗口；否则最近 N 条消息里可能一条目标库引用都没有
        Set<String> candidateScopedIds = messageIdsOfKb(assistants, scopeKbId);
        if (candidateScopedIds.size() < Math.min(limit, 5)) {
            assistants = messageMapper.selectList(assistantQuery(2000));
            candidateScopedIds = messageIdsOfKb(assistants, scopeKbId);
        }
        Set<String> scopedMessageIds = candidateScopedIds;
        return assistants.stream()
                .filter(a -> scopedMessageIds.contains(a.getId()))
                .limit(limit)
                .toList();
    }

    private static LambdaQueryWrapper<Message> assistantQuery(int limit) {
        return new LambdaQueryWrapper<Message>()
                .eq(Message::getRole, "assistant")
                .isNotNull(Message::getSources)
                .ne(Message::getSources, "")
                .orderByDesc(Message::getCreateTime)
                .last("LIMIT " + limit);
    }

    private Map<String, List<Message>> userMessagesBySession(List<Message> assistants) {
        Set<String> sessionIds = assistants.stream().map(Message::getSessionId).collect(Collectors.toSet());
        if (sessionIds.isEmpty()){ return Map.of(); }
        return messageMapper.selectList(new LambdaQueryWrapper<Message>()
                        .eq(Message::getRole, "user")
                        .in(Message::getSessionId, sessionIds)
                        .orderByAsc(Message::getSequence))
                .stream().collect(Collectors.groupingBy(Message::getSessionId));
    }

    private Set<String> candidateKnowledgeIds(List<Message> assistants) {
        Set<String> candidateIds = new HashSet<>();
        for (Message a : assistants){ candidateIds.addAll(extractKnowledgeIds(a.getSources())); }
        return candidateIds;
    }

    private record GeneratedCases(List<RetrievalEvalCase> cases, int stale) {
    }

    private GeneratedCases generateCases(List<Message> assistants, Map<String, List<Message>> bySession,
                                         Set<String> existing, Set<String> inScope) {
        List<RetrievalEvalCase> cases = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int stale = 0;
        for (Message a : assistants) {
            String question = questionBefore(a, bySession);
            if (question == null){ continue; }
            List<String> expected = extractKnowledgeIds(a.getSources());
            // stale 只统计「已失效」；作用域外的块是刻意排除，不算标签失效
            stale += (int) expected.stream().filter(id -> !existing.contains(id)).count();
            List<String> valid = expected.stream()
                    .filter(existing::contains)
                    .filter(inScope::contains)
                    .distinct().toList();
            if (valid.isEmpty() || !seen.add(question)){ continue; }
            cases.add(newCase(new CaseDraft(null, truncate(question, 200), valid, List.of(),
                    "", List.of(), "session", 0)));
        }
        return new GeneratedCases(cases, stale);
    }

    private static String questionBefore(Message a, Map<String, List<Message>> bySession) {
        Message prevUser = null;
        for (Message u : bySession.getOrDefault(a.getSessionId(), List.of())) {
            if (u.getSequence() != null && a.getSequence() != null && u.getSequence() < a.getSequence()) {
                prevUser = u;
            }
        }
        if (prevUser == null || prevUser.getContent() == null || prevUser.getContent().isBlank()){ return null; }
        return prevUser.getContent().trim();
    }

    /** 差评回流：追加单条用例（按问题去重）。 */
    public synchronized EvalCaseMutationVo addCase(String question, List<String> knowledgeIds) {
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()){ throw new BizException("问题不能为空"); }
        if (q.length() > 200){ q = q.substring(0, 200); }
        RetrievalEvalSet set = activeSet(null);
        if (set == null){ set = createSet(1, null, "manual", 0); }
        for (RetrievalEvalCase c : casesOf(set.getId(), null)) {
            if (q.equals(c.getQuestion())) {
                return new EvalCaseMutationVo(null, null, false, "评估集已存在相同问题", null, null, null);
            }
        }
        Set<String> ids = new HashSet<>(knowledgeIds == null ? List.of() : knowledgeIds);
        Set<String> existing = loadExistingKnowledgeIds(ids);
        List<String> valid = ids.stream().filter(existing::contains).distinct().toList();
        RetrievalEvalCase c = newCase(new CaseDraft(set.getId(), q, valid, List.of(), "差评回流",
                List.of(), "feedback", 1));
        c.setNeedsReview(1);
        c.setQrelsJson(RetrievalEvalGoldenValidator.normalizeQrels(null, valid));
        caseMapper.insert(c);
        return new EvalCaseMutationVo(null, null, true, null, c.getId(), valid.size(), null);
    }

    /**
     * 失败样本纳入回归集：目标作用域已有同问题用例时只补「回归」标签，不复制用例；
     * 缺失时按运行结果里的标签快照新建，避免从旧版本/旧范围回填时丢标签。
     */
    public synchronized EvalRegressionItemVo appendRegressionCase(String scopeKbId, RegressionCaseDraft draft) {
        String scope = scopeKbId == null || scopeKbId.isBlank() ? null : scopeKbId.trim();
        String question = draft == null || draft.question() == null ? "" : draft.question().trim();
        if (question.isEmpty()){ throw new BizException("问题不能为空"); }
        question = truncate(question, 200);

        RetrievalEvalSet set = activeSet(scope);
        if (set == null){ set = createSet(nextVersion(scope), scope, "regression", 0); }

        EvalRegressionItemVo tagged = tagExistingCase(set, question);
        if (tagged != null){ return tagged; }
        return createRegressionCase(set, scope, question, draft);
    }

    private EvalRegressionItemVo tagExistingCase(RetrievalEvalSet set, String question) {
        for (RetrievalEvalCase c : casesOf(set.getId(), null)) {
            if (!question.equals(c.getQuestion())){ continue; }
            Set<String> tags = new LinkedHashSet<>(parseIds(c.getTags()));
            boolean tagged = tags.add(REGRESSION_TAG);
            if (tagged) {
                c.setTags(JSON.toJSONString(tags));
                caseMapper.updateById(c);
            }
            return new EvalRegressionItemVo(c.getId(), question, null, null, null, null, 0, 0,
                    tagged ? "taggedNow" : "alreadyTagged", null, c.getId(), false);
        }
        return null;
    }

    private EvalRegressionItemVo createRegressionCase(RetrievalEvalSet set, String scope,
                                                      String question, RegressionCaseDraft draft) {
        Set<String> existing = loadExistingKnowledgeIds(draftKnowledgeIds(draft));
        List<String> valid = draft.expectedKnowledgeIds() == null ? List.of()
                : draft.expectedKnowledgeIds().stream().filter(existing::contains).distinct().toList();
        String type = RetrievalEvalGoldenValidator.normalizeAnswerability(draft.answerability());
        String action = RetrievalEvalGoldenValidator.normalizeAction(type, draft.expectedAction());
        String qrels = filterQrels(RetrievalEvalGoldenValidator.normalizeQrels(draft.qrelsJson(), valid), existing);
        String note = draft.note() == null || draft.note().isBlank() ? "失败样本回流" : draft.note().trim();
        RetrievalEvalCase c = newCase(new CaseDraft(set.getId(), question, valid, List.of(), note,
                List.of(REGRESSION_TAG), "regression", 1));
        c.setAnswerability(type);
        c.setExpectedAction(action);
        c.setQrelsJson(qrels);
        RetrievalEvalGoldenValidator.validate(c);
        caseMapper.insert(c);

        log.info("[Eval] 失败样本纳入回归集 set={} scope={} question={}", set.getId(), scope, question);
        return new EvalRegressionItemVo(c.getId(), question, null, null, null, null, 0, 0,
                "created", null, null, false);
    }

    private static Set<String> draftKnowledgeIds(RegressionCaseDraft draft) {
        Set<String> ids = new LinkedHashSet<>(draft.expectedKnowledgeIds() == null
                ? List.of() : draft.expectedKnowledgeIds());
        JSONArray rawQrels = parseArray(draft.qrelsJson());
        if (rawQrels == null) {
            return ids;
        }
        for (int i = 0; i < rawQrels.size(); i++) {
            JSONObject qrel = rawQrels.getJSONObject(i);
            if (qrel != null && qrel.getString("knowledgeId") != null){ ids.add(qrel.getString("knowledgeId")); }
        }
        return ids;
    }

    /** 失败样本回流的持久化参数；用记录对象而不是长参数列表，避免新增端点时继续加参数。 */
    public record RegressionCaseDraft(String question, List<String> expectedKnowledgeIds,
                                      String answerability, String expectedAction,
                                      String qrelsJson, String note) {
    }

    // ==================== 用例维护 ====================

    public EvalCaseMutationVo createCase(JSONObject body) {
        RetrievalEvalSet set = resolveMutationSet(body);
        String q = body == null ? null : body.getString("question");
        if (q == null || q.isBlank()){ throw new BizException("问题不能为空"); }
        for (RetrievalEvalCase c : casesOf(set.getId(), null)) {
            if (q.trim().equals(c.getQuestion())){ throw new BizException("评估集已存在相同问题"); }
        }
        List<String> expected = validIds(body.getJSONArray("expectedKnowledgeIds"));
        List<String> docs = body.getJSONArray("expectedDocIds") == null ? List.of()
                : body.getJSONArray("expectedDocIds").toJavaList(String.class);
        RetrievalEvalCase c = newCase(new CaseDraft(set.getId(), truncate(q.trim(), 200), expected, docs,
                body.getString("note"), body.getJSONArray("tags") == null ? List.of()
                        : body.getJSONArray("tags").toJavaList(String.class),
                body.getString("source") == null ? "manual" : body.getString("source"),
                body.getIntValue("humanVerified", 0)));
        RetrievalEvalGoldenValidator.apply(c, body, expected);
        RetrievalEvalGoldenValidator.validate(c);
        caseMapper.insert(c);
        return new EvalCaseMutationVo(null, null, true, null, c.getId(), null, null);
    }

    public EvalCaseMutationVo updateCase(String id, JSONObject body) {
        RetrievalEvalCase c = caseMapper.selectById(id);
        if (c == null){ throw new BizException(404, "用例不存在"); }
        applyBody(c, body);
        RetrievalEvalGoldenValidator.validate(c);
        if (isConfirmed(c)) {
            c.setReviewedBy(RequestUser.uid());
            c.setReviewedAt(LocalDateTime.now());
        }
        caseMapper.updateById(c);
        return new EvalCaseMutationVo(true, null, null, null, null, null, null);
    }

    private void applyBody(RetrievalEvalCase c, JSONObject body) {
        if (body == null){ return; }
        applyQuestionField(c, body);
        applyExpectedIdsField(c, body);
        applyExpectedDocIdsField(c, body);
        if (body.containsKey("note")){ c.setNote(body.getString("note")); }
        applyTagsField(c, body);
        if (body.containsKey("humanVerified")){ c.setHumanVerified(body.getIntValue("humanVerified", 0)); }
        if (hasGoldenFields(body)) {
            RetrievalEvalGoldenValidator.apply(c, body, parseIds(c.getExpectedKnowledgeIds()));
        }
        if (body.containsKey("enabled")){ c.setEnabled(body.getIntValue("enabled", 1)); }
        if (body.containsKey("source")){ c.setSource(body.getString("source")); }
    }

    private void applyQuestionField(RetrievalEvalCase c, JSONObject body) {
        if (!body.containsKey("question")){ return; }
        String q = body.getString("question");
        if (q == null || q.isBlank()){ throw new BizException("问题不能为空"); }
        c.setQuestion(truncate(q.trim(), 200));
    }

    private void applyExpectedIdsField(RetrievalEvalCase c, JSONObject body) {
        if (!body.containsKey("expectedKnowledgeIds")){ return; }
        c.setExpectedKnowledgeIds(JSON.toJSONString(validIds(body.getJSONArray("expectedKnowledgeIds"))));
    }

    private void applyExpectedDocIdsField(RetrievalEvalCase c, JSONObject body) {
        if (!body.containsKey("expectedDocIds")){ return; }
        c.setExpectedDocIds(JSON.toJSONString(body.getJSONArray("expectedDocIds") == null ? List.of()
                : body.getJSONArray("expectedDocIds").toJavaList(String.class)));
    }

    private void applyTagsField(RetrievalEvalCase c, JSONObject body) {
        if (!body.containsKey("tags")){ return; }
        c.setTags(JSON.toJSONString(body.getJSONArray("tags") == null ? List.of()
                : body.getJSONArray("tags").toJavaList(String.class)));
    }

    public EvalCaseMutationVo deleteCase(String id) {
        RetrievalEvalCase c = caseMapper.selectById(id);
        if (c == null){ throw new BizException(404, "用例不存在"); }
        caseMapper.deleteById(id);
        return new EvalCaseMutationVo(null, true, null, null, null, null, null);
    }

    public EvalCaseMutationVo importCases(JSONObject body) {
        RetrievalEvalSet set = resolveMutationSet(body);
        JSONArray arr = body == null ? null : body.getJSONArray("cases");
        if (arr == null || arr.isEmpty()){ throw new BizException("导入内容为空"); }
        Set<String> existingQuestions = casesOf(set.getId(), null).stream()
                .map(RetrievalEvalCase::getQuestion).collect(Collectors.toSet());
        int added = 0;
        int skipped = 0;
        for (int i = 0; i < arr.size(); i++) {
            JSONObject c = arr.getJSONObject(i);
            String q = c.getString("question");
            if (q == null || q.isBlank() || !existingQuestions.add(q.trim())) {
                skipped++;
                continue;
            }
            List<String> expected = validIds(c.getJSONArray("expectedKnowledgeIds"));
            List<String> docs = c.getJSONArray("expectedDocIds") == null ? List.of()
                    : c.getJSONArray("expectedDocIds").toJavaList(String.class);
            RetrievalEvalCase entity = newCase(new CaseDraft(set.getId(), truncate(q.trim(), 200), expected, docs,
                    c.getString("note"), c.getJSONArray("tags") == null ? List.of()
                            : c.getJSONArray("tags").toJavaList(String.class),
                    c.getString("source") == null ? "import" : c.getString("source"),
                    c.getIntValue("humanVerified", 0)));
            RetrievalEvalGoldenValidator.apply(entity, c, expected);
            RetrievalEvalGoldenValidator.validate(entity);
            caseMapper.insert(entity);
            added++;
        }
        return new EvalCaseMutationVo(null, null, true, null, null, added, skipped);
    }

    /** 导出为可再导入的 JSON。 */
    public EvalExportCasesVo exportCases(String setId) {
        RetrievalEvalSet set = setId == null || setId.isBlank() ? requireActiveSet() : setMapper.selectById(setId);
        if (set == null){ throw new BizException(404, "评估集不存在"); }
        List<EvalExportCaseVo> rows = new ArrayList<>();
        for (RetrievalEvalCase c : casesOf(set.getId(), null)) {
            rows.add(new EvalExportCaseVo(
                    c.getQuestion(),
                    parseIds(c.getExpectedKnowledgeIds()),
                    parseIds(c.getExpectedDocIds()),
                    c.getNote(),
                    parseIds(c.getTags()),
                    c.getSource(),
                    c.getHumanVerified(),
                    c.getAnswerability(),
                    c.getExpectedAction(),
                    parseIds(c.getGoldFacts()),
                    parseObjects(c.getQrelsJson()),
                    c.getViewerPolicy(),
                    needsReviewOf(c)));
        }
        return new EvalExportCasesVo(set.getVersion(), set.getGeneratedAt(), set.getScopeKbId(), rows);
    }

    // ==================== 工具 ====================

    public RetrievalEvalSet requireActiveSet() {
        RetrievalEvalSet set = activeSet(null);
        if (set == null){ throw new BizException("评估集为空，请先生成评估集"); }
        return set;
    }

    /**
     * 用例写入目标集：显式 setId 优先；否则按 scopeKbId 找该库当前集；
     * 都不传时保持旧行为写全库集。单库集不存在时明确提示先生成，
     * 避免在「已切到某库」的界面上把新题悄悄写进全库集。
     */
    private RetrievalEvalSet resolveMutationSet(JSONObject body) {
        MutationScope scope = mutationScope(body);
        if (scope.setId() != null){ return requireSet(scope.setId()); }
        if (scope.scopeKbId() != null) {
            RetrievalEvalSet set = activeSet(scope.scopeKbId());
            if (set == null){ throw new BizException("该知识库还没有评估集，请先在当前范围点「重新生成评估集」"); }
            return set;
        }
        return requireActiveSet();
    }

    /** 用例写入范围；setId 优先于 scopeKbId，便于导入时直接指定历史版本。 */
    record MutationScope(String setId, String scopeKbId) {
    }

    static MutationScope mutationScope(JSONObject body) {
        if (body == null){ return new MutationScope(null, null); }
        return new MutationScope(blankToNull(body.getString("setId")),
                blankToNull(body.getString("scopeKbId")));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public RetrievalEvalSet requireSet(String setId) {
        RetrievalEvalSet set = setId == null || setId.isBlank() ? activeSet(null) : setMapper.selectById(setId);
        if (set == null){ throw new BizException(404, "评估集不存在"); }
        return set;
    }

    public Set<String> staleIds(RetrievalEvalCase c) {
        List<String> expected = parseIds(c.getExpectedKnowledgeIds());
        if (expected.isEmpty()){ return Set.of(); }
        Set<String> existing = loadExistingKnowledgeIds(new HashSet<>(expected));
        return expected.stream().filter(id -> !existing.contains(id))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public Set<String> loadExistingKnowledgeIds(Set<String> ids) {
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

    /** 把知识块 ID 映射回知识库范围（生成按库评估集时过滤）。 */
    protected Set<String> knowledgeIdsOfKb(Set<String> knowledgeIds, String kbId) {
        if (knowledgeIds == null || knowledgeIds.isEmpty()){ return Set.of(); }
        try {
            List<Knowledge> ks = knowledgeMapper.selectBatchIds(knowledgeIds);
            Set<String> docIds = ks.stream().map(Knowledge::getDocId).filter(x -> x != null)
                .collect(Collectors.toSet());
            if (docIds.isEmpty()){ return Set.of(); }
            Map<String, String> docToKb = documentMapper.selectBatchIds(docIds).stream()
                    .filter(d -> d.getKbId() != null)
                    .collect(Collectors.toMap(AiDocument::getId, AiDocument::getKbId, (a, b) -> a));
            return ks.stream()
                    .filter(k -> kbId.equals(docToKb.get(k.getDocId())))
                    .map(Knowledge::getId)
                    .collect(Collectors.toSet());
        } catch (Exception e) {
            log.warn("[Eval] 知识库范围过滤失败，按全库处理: {}", e.getMessage());
            return knowledgeIds;
        }
    }

    /** 找出引用了目标知识库的 assistant 消息 ID（用于单库生成时先筛消息再选 Top N）。 */
    protected Set<String> messageIdsOfKb(List<Message> assistants, String kbId) {
        Set<String> allKnowledgeIds = new HashSet<>();
        for (Message m : assistants){ allKnowledgeIds.addAll(extractKnowledgeIds(m.getSources())); }
        Set<String> inScope = knowledgeIdsOfKb(allKnowledgeIds, kbId);
        if (inScope.isEmpty()){ return Set.of(); }
        Set<String> out = new HashSet<>();
        for (Message m : assistants) {
            if (extractKnowledgeIds(m.getSources()).stream().anyMatch(inScope::contains)){ out.add(m.getId()); }
        }
        return out;
    }

    public Map<String, Object> resolveTitles(Collection<String> knowledgeIds, Collection<String> docIds) {
        Map<String, String> titles = new HashMap<>();
        Map<String, String> docs = new HashMap<>();
        fillTitles(knowledgeIds, docIds, titles, docs);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("knowledge", titles);
        out.put("docs", docs);
        return out;
    }

    private void fillTitles(Collection<String> knowledgeIds, Collection<String> docIds,
                            Map<String, String> titles, Map<String, String> docNames) {
        if (knowledgeIds != null && !knowledgeIds.isEmpty()) {
            try {
                List<String> ids = new ArrayList<>(knowledgeIds);
                for (int i = 0; i < ids.size(); i += 500) {
                    List<String> batch = ids.subList(i, Math.min(i + 500, ids.size()));
                    knowledgeMapper.selectBatchIds(batch).forEach(k ->
                            titles.put(k.getId(), k.getTitle() == null || k.getTitle()
                                .isBlank() ? k.getId() : k.getTitle()));
                }
            } catch (Exception ignored) {
            }
        }
        if (docIds != null && !docIds.isEmpty()) {
            try {
                documentMapper.selectBatchIds(docIds).forEach(d ->
                        docNames.put(d.getId(), d.getFileName() == null ? d.getId() : d.getFileName()));
            } catch (Exception ignored) {
            }
        }
    }

    private RetrievalEvalSet createSet(int version, String scopeKbId, String source, int stale) {
        RetrievalEvalSet set = new RetrievalEvalSet();
        set.setName(scopeKbId == null ? "默认评估集" : "知识库评估集");
        set.setVersion(version);
        set.setScopeKbId(scopeKbId == null || scopeKbId.isBlank() ? null : scopeKbId);
        set.setGeneratedAt(LocalDateTime.now());
        set.setSource(source);
        set.setStaleExpected(stale);
        set.setCreatedBy(RequestUser.uid());
        setMapper.insert(set);
        return set;
    }

    private int nextVersion(String scopeKbId) {
        RetrievalEvalSet latest = activeSet(scopeKbId);
        return latest == null || latest.getVersion() == null ? 1 : latest.getVersion() + 1;
    }

    /** 新建用例的持久化参数；用记录对象封装长参数列表。 */
    private record CaseDraft(String setId, String question, List<String> expected,
                             List<String> docs, String note, List<String> tags,
                             String source, int humanVerified) {
    }

    private RetrievalEvalCase newCase(CaseDraft draft) {
        RetrievalEvalCase c = new RetrievalEvalCase();
        c.setId(UUID.randomUUID().toString().replace("-", ""));
        c.setSetId(draft.setId());
        c.setQuestion(draft.question());
        c.setExpectedKnowledgeIds(JSON.toJSONString(draft.expected() == null ? List.of() : draft.expected()));
        c.setExpectedDocIds(JSON.toJSONString(draft.docs() == null ? List.of() : draft.docs()));
        c.setNote(draft.note());
        c.setTags(JSON.toJSONString(draft.tags() == null ? List.of() : draft.tags()));
        c.setSource(draft.source() == null ? "manual" : draft.source());
        c.setHumanVerified(draft.humanVerified());
        c.setAnswerability("answerable_in_scope");
        c.setExpectedAction("answer");
        c.setGoldFacts(JSON.toJSONString(List.of()));
        c.setViewerPolicy("normal_user_non_admin");
        c.setNeedsReview(draft.humanVerified() == 1 ? 0 : 1);
        c.setQrelsJson(RetrievalEvalGoldenValidator.normalizeQrels(null, draft.expected()));
        c.setEnabled(1);
        return c;
    }

    private boolean isConfirmed(RetrievalEvalCase c) {
        return needsReviewOf(c) == 0;
    }

    private boolean hasGoldenFields(JSONObject body) {
        return body.containsKey("answerability") || body.containsKey("expectedAction")
                || body.containsKey("qrels") || body.containsKey("qrelsJson")
                || body.containsKey("goldFacts") || body.containsKey("viewerPolicy")
                || body.containsKey("needsReview");
    }

    private int needsReviewOf(RetrievalEvalCase c) {
        return c.getNeedsReview() == null ? 1 : c.getNeedsReview();
    }

    private List<Map<String, Object>> parseObjects(String json) {
        if (json == null || json.isBlank()){ return List.of(); }
        try {
            JSONArray arr = JSON.parseArray(json);
            if (arr == null){ return List.of(); }
            List<Map<String, Object>> out = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                if (obj != null){ out.add(obj); }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 逗号串/JSON 数组 → id 列表（供视图组装复用，避免第二份解析）。 */
    static List<String> parseIdsStatic(String json) {
        if (json == null || json.isBlank()){ return List.of(); }
        try {
            if (json.trim().startsWith("[")) {
                return JSON.parseArray(json).toJavaList(String.class);
            }
        } catch (Exception ignored) {
            // 非 JSON 按逗号串处理
        }
        return java.util.Arrays.stream(json.split(","))
                .map(String::trim).filter(v -> !v.isEmpty()).toList();
    }

    /** JSON 数组 → Map 列表（坏数据返回空列表）。 */
    static List<Map<String, Object>> parseObjectsStatic(String json) {
        if (json == null || json.isBlank()){ return List.of(); }
        try {
            JSONArray arr = JSON.parseArray(json);
            List<Map<String, Object>> out = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) {
                var o = arr.getJSONObject(i);
                if (o != null){ out.add(o); }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    public List<String> parseIds(String json) {
        if (json == null || json.isBlank()){ return new ArrayList<>(); }
        try {
            JSONArray arr = JSON.parseArray(json);
            return arr == null ? new ArrayList<>() : arr.toJavaList(String.class);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private List<String> validIds(JSONArray arr) {
        if (arr == null){ return List.of(); }
        Set<String> ids = new HashSet<>(arr.toJavaList(String.class));
        Set<String> existing = loadExistingKnowledgeIds(ids);
        return ids.stream().filter(existing::contains).distinct().toList();
    }

    private List<String> extractKnowledgeIds(String sourcesJson) {
        List<String> ids = new ArrayList<>();
        try {
            JSONArray arr = JSON.parseArray(sourcesJson);
            if (arr == null){ return ids; }
            for (int i = 0; i < arr.size(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (o != null && o.getString("knowledgeId") != null){ ids.add(o.getString("knowledgeId")); }
            }
        } catch (Exception ignored) {
        }
        return ids;
    }

    private static String truncate(String s, int max) {
        if (s == null){ return ""; }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static JSONArray parseArray(String json) {
        if (json == null || json.isBlank()){ return null; }
        try {
            return JSON.parseArray(json);
        } catch (Exception e) {
            return null;
        }
    }

    /** 只保留仍存在的知识块 qrel；失效块不进入新用例，避免一出生就是 stale。 */
    private static String filterQrels(String qrelsJson, Set<String> existing) {
        JSONArray arr = parseArray(qrelsJson);
        if (arr == null){ return "[]"; }
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.size(); i++) {
            JSONObject qrel = arr.getJSONObject(i);
            if (qrel != null && existing.contains(qrel.getString("knowledgeId"))){ out.add(qrel); }
        }
        return out.toJSONString();
    }
}
