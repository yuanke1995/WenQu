package com.wenqu.ai.service.ops;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.TraceQuery;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.QaFeedbackMapper;
import com.wenqu.ai.mapper.QaLogMapper;
import com.wenqu.ai.mapper.TraceSampleMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.QaFeedback;
import com.wenqu.ai.model.QaLog;
import com.wenqu.ai.model.TraceSample;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.service.agents.PlatformAgentLookup;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.eval.RetrievalEvaluationService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.trace.TraceChatDetailVo;
import com.wenqu.ai.vo.trace.TraceChatMessageVo;
import com.wenqu.ai.vo.trace.TraceDismissVo;
import com.wenqu.ai.vo.trace.TraceFeedbackVo;
import com.wenqu.ai.vo.trace.TraceLabelVo;
import com.wenqu.ai.vo.trace.TracePageVo;
import com.wenqu.ai.vo.trace.TracePoolPageVo;
import com.wenqu.ai.vo.trace.TracePoolRowVo;
import com.wenqu.ai.vo.trace.TraceRowVo;
import com.wenqu.ai.vo.trace.TraceSampleResultVo;
import com.wenqu.ai.vo.trace.TraceStatsVo;
import com.wenqu.ai.vo.trace.TraceWorkflowDetailVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Trace 与运营闭环（Coze Loop 模式）：
 * <ul>
 *   <li><b>统一执行 trace</b>：对话型（qa_log + 回答消息全过程 + 反馈）与工作流型（run 节点级 trace）
 *       一个口径看——列表同构、详情按类型展开；这是把散在看板/会话/运行历史三处的执行记录聚成一处；</li>
 *   <li><b>线上自动采样 → 标注 → 回流评测集</b>：定时任务按「差评必采 + 无引用 N 条 + 随机 N 条」入池，
 *       运营在池里标定期望命中的知识块后 {@link RetrievalEvaluationService#addCase} 回流（评测集版本化机制不动）。</li>
 * </ul>
 * <p>
 * 归属口径：trace 视图是<b>运营功能</b>（对标 Coze Loop），端点不进普通用户白名单——RBAC 下管理员直通、
 * 普通角色默认 403，工作流 run 详情也不做逐条归属校验（运营视角看全部，与看板统计同权限面）。
 * <p>
 * 数据边界（如实）：部分日志的 message_id/agent_id 为空——详情对这类行按「摘要视图」降级展示
 * （不带全过程），采样池只收 <b>有 message_id 关联</b>的日志。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TraceService {

    private final QaLogMapper qaLogMapper;
    private final QaFeedbackMapper feedbackMapper;
    private final MessageMapper messageMapper;
    private final TraceSampleMapper sampleMapper;
    private final WorkflowRunMapper runMapper;
    private final WorkflowMapper workflowMapper;
    private final AgentMapper agentMapper;
    /** 平台共享单行（网页操作助手）跨租户解析：本租户的 in 查询扫不到它 */
    private final PlatformAgentLookup platformAgentLookup;
    private final RetrievalEvaluationService evalService;
    private final ConfigService configService;

    // --------------------------------------------------------------------------------------------------
    // 统一执行 trace
    // --------------------------------------------------------------------------------------------------

    /**
     * 执行列表（kind=chat 对话 / workflow 工作流；两类各自独立分页，不做跨类归一——
     * 归一分页要在 SQL 层 union 两种截然不同的行结构，复杂度买不来运营价值，前端用类型筛选切换）。
     *
     * @param keyword     问题/入参关键词（like）
     * @param hasCitation 对话型：有无引用（0/1）；工作流忽略
     * @param rating      对话型：评分（1 赞 / 0 差评，按反馈表 message_id 关联）；工作流忽略
     * @param days        只看最近 N 天（0=不限）
     */
    public TracePageVo list(TraceQuery query) {
        int p = Math.max(1, query.getPage());
        int s = Math.min(Math.max(10, query.getSize()), 100);
        if ("workflow".equals(query.getKind())) {
            return listWorkflowRuns(p, s, query.getKeyword(), query.getDays());
        }
        return listChat(p, s, query.getKeyword(), query.getHasCitation(), query.getRating(),
                query.getDays(), query.getAgentId());
    }

    private TracePageVo listChat(int page, int size, String keyword,
                                         Integer hasCitation, Integer rating, Integer days, String agentId) {
        LambdaQueryWrapper<QaLog> qw = new LambdaQueryWrapper<QaLog>();
        if (keyword != null && !keyword.isBlank()){ qw.like(QaLog::getQuestion, keyword.trim()); }
        if (hasCitation != null){ qw.eq(QaLog::getHasCitation, hasCitation); }
        if (agentId != null && !agentId.isBlank()){ qw.eq(QaLog::getAgentId, agentId); }
        if (days != null && days > 0){ qw.ge(QaLog::getCreatedAt, LocalDateTime.now().minusDays(days)); }
        // 评分筛选：反馈表按 rating 拿 messageIds（新日志才有 message_id 关联，存量行不参与评分筛选）
        if (rating != null) {
            List<QaFeedback> fbs = feedbackMapper.selectList(new LambdaQueryWrapper<QaFeedback>()
                    .eq(QaFeedback::getRating, rating).orderByDesc(QaFeedback::getCreatedAt).last("LIMIT 2000"));
            List<String> mids = fbs.stream().map(QaFeedback::getMessageId).filter(Objects::nonNull).toList();
            qw.in(!mids.isEmpty(), QaLog::getMessageId, mids);
            if (mids.isEmpty()) {
                return new TracePageVo(List.of(), 0, page, size);
            }
        }
        qw.orderByDesc(QaLog::getCreatedAt);
        Page<QaLog> pg = qaLogMapper.selectPage(new Page<>(page, size), qw);
        // 批量补评分与智能体名（一页一次 in 查询，非逐行查表）
        List<String> mids = pg.getRecords().stream().map(QaLog::getMessageId)
                .filter(Objects::nonNull).toList();
        Map<String, Integer> ratings = feedbackRatings(mids);
        Map<String, String> agentNames = agentNames(pg.getRecords().stream().map(QaLog::getAgentId)
                .filter(a -> a != null && !a.isBlank()).distinct().toList());
        List<TraceRowVo> rows = new ArrayList<>();
        for (QaLog l : pg.getRecords()) {
            boolean linked = l.getMessageId() != null;
            String aid = l.getAgentId();
            rows.add(new TraceRowVo(
                    l.getId(), "chat", l.getCreatedAt(), l.getQuestion(), l.getAnswerSummary(),
                    l.getElapsedMs() == null ? null : l.getElapsedMs().longValue(),
                    aid,
                    // 未绑定留空由前端显示「全局」，已删除的回退显示 id
                    aid == null || aid.isBlank() ? null : agentNames.getOrDefault(aid, aid),
                    l.getHasCitation(), l.getDeepThink(),
                    l.getHitDocIds() == null || l.getHitDocIds().isBlank()
                            ? 0 : l.getHitDocIds().split(",").length,
                    linked,
                    linked ? ratings.get(l.getMessageId()) : null,
                    null, null, null, null));
        }
        return new TracePageVo(rows, pg.getTotal(), page, size);
    }

    private TracePageVo listWorkflowRuns(int page, int size, String keyword, Integer days) {
        LambdaQueryWrapper<WorkflowRun> qw = new LambdaQueryWrapper<WorkflowRun>();
        if (keyword != null && !keyword.isBlank()){ qw.like(WorkflowRun::getInputs, keyword.trim()); }
        if (days != null && days > 0){ qw.ge(WorkflowRun::getStartedAt, LocalDateTime.now().minusDays(days)); }
        qw.orderByDesc(WorkflowRun::getStartedAt);
        Page<WorkflowRun> pg = runMapper.selectPage(new Page<>(page, size), qw);
        Map<String, String> wfNames = new HashMap<>();
        List<TraceRowVo> rows = new ArrayList<>();
        for (WorkflowRun r : pg.getRecords()) {
            String wfName = wfNames.computeIfAbsent(r.getWorkflowId(), this::workflowName);
            rows.add(new TraceRowVo(
                    r.getId(), "workflow", r.getStartedAt(), wfName, firstInput(r.getInputs()),
                    r.getDurationMs(), null, null, null, null, null, null, null,
                    r.getStatus(), r.getTriggerType(), r.getVersion(), r.getWorkflowId()));
        }
        return new TracePageVo(rows, pg.getTotal(), page, size);
    }

    /** 对话型详情：日志 + 回答消息全过程（sources/toolCalls/tokens/timeline）+ 反馈 + 采样状态 */
    public TraceChatDetailVo chatDetail(String logId) {
        QaLog l = qaLogMapper.selectById(logId);
        if (l == null){ throw new BizException(404, "执行记录不存在"); }
        TraceChatMessageVo msg = null;
        TraceFeedbackVo feedback = null;
        if (l.getMessageId() != null && !l.getMessageId().isBlank()) {
            Message m = messageMapper.selectById(l.getMessageId());
            if (m != null) {
                msg = new TraceChatMessageVo(m.getId(), m.getContent(), parseList(m.getSources()),
                        parseList(m.getToolCalls()), parseMap(m.getTokens()), parseList(m.getTimeline()),
                        m.getAgentName());
                QaFeedback fb = feedbackMapper.selectOne(new LambdaQueryWrapper<QaFeedback>()
                        .eq(QaFeedback::getMessageId, m.getId()).last("LIMIT 1"));
                if (fb != null) {
                    feedback = new TraceFeedbackVo(fb.getRating(),
                            fb.getFeedbackText() == null ? "" : fb.getFeedbackText());
                }
            }
        }
        TraceSample sample = sampleMapper.selectOne(new LambdaQueryWrapper<TraceSample>()
                .eq(TraceSample::getQaLogId, l.getId()).last("LIMIT 1"));
        return new TraceChatDetailVo("chat", l, msg, feedback, sample);
    }

    /** 工作流型详情：run 全量（含 node_traces）+ 工作流名（运营视角不做归属校验，见类注释） */
    public TraceWorkflowDetailVo workflowDetail(String runId) {
        WorkflowRun r = runMapper.selectById(runId);
        if (r == null){ throw new BizException(404, "运行记录不存在"); }
        Workflow wf = workflowMapper.selectById(r.getWorkflowId());
        return new TraceWorkflowDetailVo("workflow", r,
                wf == null ? r.getWorkflowId() : wf.getName());
    }

    // --------------------------------------------------------------------------------------------------
    // 采样池（线上自动采样 → 标注 → 回流评测集）
    // --------------------------------------------------------------------------------------------------

    /**
     * 每日采样（ScheduleCenter 周期调用，间隔 trace.samplingIntervalMs，≤0 暂停；唯一键兜底幂等）：
     * ① 差评必采（近 24h 的 rating=0 反馈，能关联到日志的）；② 无引用采 N 条；③ 随机常规采 N 条。
     * 只收 <b>有 message_id 关联</b>的日志——存量行无关联键，标注时还原不了全过程，进池只有摘要没有价值。
     */
    public synchronized TraceSampleResultVo sampleDaily() {
        int randomN = Math.max(0, configService.getInt("trace.sampleRandomDaily", 20));
        int nohitN = Math.max(0, configService.getInt("trace.sampleNoHitDaily", 10));
        LocalDateTime since = LocalDateTime.now().minusHours(24);
        int bad = sampleBad(since);
        int nohit = sampleByCitation(since, nohitN);
        int random = sampleRandom(since, randomN);
        if ((bad + nohit + random) > 0) {
            log.info("[TRACE] 线上采样完成：差评 {} / 无引用 {} / 随机 {}", bad, nohit, random);
        }
        return new TraceSampleResultVo(bad, nohit, random, bad + nohit + random);
    }

    private int sampleBad(LocalDateTime since) {
        List<QaFeedback> dislikes = feedbackMapper.selectList(new LambdaQueryWrapper<QaFeedback>()
                .eq(QaFeedback::getRating, 0).ge(QaFeedback::getCreatedAt, since));
        int n = 0;
        for (QaFeedback f : dislikes) {
            QaLog l = qaLogMapper.selectOne(new LambdaQueryWrapper<QaLog>()
                    .eq(QaLog::getMessageId, f.getMessageId()).last("LIMIT 1"));
            if (l == null){ continue; }// 存量行无关联键（或消息已删）// 存量行无关联键（或消息已删）
            n += insertSample(l.getId(), l.getMessageId(), "bad", f.getFeedbackText()) ? 1 : 0;
        }
        return n;
    }

    private int sampleByCitation(LocalDateTime since, int limit) {
        if (limit <= 0){ return 0; }
        List<QaLog> candidates = qaLogMapper.selectList(new LambdaQueryWrapper<QaLog>()
                .eq(QaLog::getHasCitation, 0).isNotNull(QaLog::getMessageId)
                .ge(QaLog::getCreatedAt, since)
                .orderByDesc(QaLog::getCreatedAt).last("LIMIT " + (limit * 3)));
        return insertUnsampled(candidates, "nohit", limit);
    }

    private int sampleRandom(LocalDateTime since, int limit) {
        if (limit <= 0){ return 0; }
        List<QaLog> candidates = qaLogMapper.selectList(new LambdaQueryWrapper<QaLog>()
                .isNotNull(QaLog::getMessageId).ge(QaLog::getCreatedAt, since)
                .orderByDesc(QaLog::getCreatedAt).last("LIMIT " + (limit * 3)));
        // 候选倒序取前 3N 再"隔行跳跃"取 N 条——比 ORDER BY RAND() 便宜，分布也够散（运营采样不需要随机数级的均匀）
        List<QaLog> spread = new ArrayList<>();
        int step = Math.max(1, candidates.size() / Math.max(1, limit));
        for (int i = 0; i < candidates.size() && spread.size() < limit; i += step) {
            spread.add(candidates.get(i));
        }
        return insertUnsampled(spread, "random", limit);
    }

    /** 逐条入池（uk_qalog 唯一键挡重复），返回成功条数 */
    private int insertUnsampled(List<QaLog> candidates, String source, int limit) {
        int n = 0;
        for (QaLog l : candidates) {
            if (n >= limit){ break; }
            n += insertSample(l.getId(), l.getMessageId(), source, null) ? 1 : 0;
        }
        return n;
    }

    private boolean insertSample(String qaLogId, String messageId, String source, String note) {
        try {
            TraceSample s = new TraceSample();
            s.setId(UUID.randomUUID().toString());
            s.setQaLogId(qaLogId);
            s.setMessageId(messageId);
            s.setSource(source);
            s.setStatus("pending");
            s.setNote(note);
            s.setCreatedAt(LocalDateTime.now());
            sampleMapper.insert(s);
            return true;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return false;   // 已在池里（唯一键兜底，幂等）
        }
    }

    /** 采样池列表（status 空=全部） */
    public TracePoolPageVo pool(String status, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(10, size), 100);
        LambdaQueryWrapper<TraceSample> qw = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank() && !"all".equals(status)){ qw.eq(TraceSample::getStatus, status); }
        qw.orderByDesc(TraceSample::getCreatedAt);
        Page<TraceSample> pg = sampleMapper.selectPage(new Page<>(p, s), qw);
        List<TracePoolRowVo> rows = new ArrayList<>();
        for (TraceSample t : pg.getRecords()) {
            QaLog l = qaLogMapper.selectById(t.getQaLogId());
            rows.add(new TracePoolRowVo(
                    t.getId(), t.getQaLogId(), t.getSource(), t.getStatus(), t.getNote(),
                    t.getCreatedAt(), t.getLabeledAt(), t.getLabeledBy(),
                    l == null ? null : l.getQuestion(),
                    l == null ? null : l.getAnswerSummary(),
                    l == null ? null : l.getElapsedMs()));
        }
        return new TracePoolPageVo(rows, pg.getTotal(), p, s);
    }

    /**
     * 标注并回流评测集：期望命中的知识块至少 1 个（与差评样本「加入评估集」同门槛——
     * 评测的语义是"这些块应当被检索到"，空集没有可判定的期望）；回流成功才置 labeled。
     */
    public TraceLabelVo label(String id, List<String> knowledgeIds, String note) {
        TraceSample t = sampleMapper.selectById(id);
        if (t == null){ throw new BizException(404, "采样记录不存在"); }
        if (!"pending".equals(t.getStatus())){ throw new BizException("该样本已处理（" + t.getStatus() + "）"); }
        List<String> kbs = knowledgeIds == null ? List.of() : knowledgeIds.stream()
                .filter(k -> k != null && !k.isBlank()).distinct().toList();
        if (kbs.isEmpty()){ throw new BizException("请至少选择 1 个期望命中的知识块（评测语义是「这些块应当被检索到」）"); }
        QaLog l = qaLogMapper.selectById(t.getQaLogId());
        if (l == null){ throw new BizException("关联的问答日志已不存在，无法标注"); }
        var res = evalService.addCase(l.getQuestion(), kbs);
        t.setStatus("labeled");
        t.setNote(note == null || note.isBlank() ? t.getNote() : note.trim());
        t.setLabeledBy(RequestUser.uid());
        t.setLabeledAt(LocalDateTime.now());
        sampleMapper.updateById(t);
        log.info("[TRACE] 样本回流评测集：sample={} question={} 知识块 {} 个", id, l.getQuestion(), kbs.size());
        return new TraceLabelVo(true, res);
    }

    /** 忽略（不回流） */
    public TraceDismissVo dismiss(String id) {
        TraceSample t = sampleMapper.selectById(id);
        if (t == null){ throw new BizException(404, "采样记录不存在"); }
        if (!"pending".equals(t.getStatus())){ throw new BizException("该样本已处理（" + t.getStatus() + "）"); }
        t.setStatus("dismissed");
        t.setLabeledBy(RequestUser.uid());
        t.setLabeledAt(LocalDateTime.now());
        sampleMapper.updateById(t);
        return new TraceDismissVo(true);
    }

    /** 池子概览（看板小卡）：各状态计数 + 最近入池时间 + 已进入体检的样本数 */
    public TraceStatsVo stats() {
        TraceSample latest = sampleMapper.selectOne(new LambdaQueryWrapper<TraceSample>()
                .orderByDesc(TraceSample::getCreatedAt).last("LIMIT 1"));
        return new TraceStatsVo(
                countStatus("pending"), countStatus("labeled"), countStatus("dismissed"),
                latest == null ? null : latest.getCreatedAt(), inCheckupCount());
    }

    private long countStatus(String status) {
        return sampleMapper.selectCount(new LambdaQueryWrapper<TraceSample>()
                .eq(TraceSample::getStatus, status));
    }

    /**
     * 漏斗最后一格「已进入体检对比」：回流的样本在最近一次体检跑之前就已标注，
     * 才算真正参与了这一轮对比（之后标注的只会等下一轮）。没有体检报告时为 0，如实展示。
     */
    private long inCheckupCount() {
        try {
            Map<String, Object> report = evalService.lastAutoReport();
            Object runTime = report == null ? null : report.get("runTime");
            if (runTime == null){ return 0; }
            LocalDateTime at = LocalDateTime.parse(String.valueOf(runTime),
                    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            return sampleMapper.selectCount(new LambdaQueryWrapper<TraceSample>()
                    .eq(TraceSample::getStatus, "labeled")
                    .le(TraceSample::getLabeledAt, at));
        } catch (Exception e) {
            log.debug("[TRACE] 统计已参与体检样本失败: {}", e.getMessage());
            return 0;
        }
    }

    // --------------------------------------------------------------------------------------------------
    // 内部
    // --------------------------------------------------------------------------------------------------

    private Map<String, Integer> feedbackRatings(List<String> messageIds) {
        Map<String, Integer> out = new HashMap<>();
        if (messageIds == null || messageIds.isEmpty()){ return out; }
        for (QaFeedback f : feedbackMapper.selectList(new LambdaQueryWrapper<QaFeedback>()
                .in(QaFeedback::getMessageId, messageIds))) {
            out.put(f.getMessageId(), f.getRating());
        }
        return out;
    }

    /** 批量解析智能体名（一次 in 查询；名称异常的行跳过，调用方对查不到的回退显示 id） */
    private Map<String, String> agentNames(List<String> agentIds) {
        if (agentIds == null || agentIds.isEmpty()){ return Map.of(); }
        Map<String, String> out = new java.util.HashMap<>(agentMapper.selectBatchIds(agentIds).stream()
                .filter(a -> a.getName() != null && !a.getName().isBlank())
                .collect(Collectors.toMap(Agent::getId, Agent::getName, (a, b) -> a)));
        // 平台共享行在保留租户里，上面的 in 查询按本租户谓词扫不到——逐个别名补一次
        for (String id : agentIds) {
            if (out.containsKey(id)){ continue; }
            Agent g = platformAgentLookup.find(id);
            if (g != null && g.getName() != null && !g.getName().isBlank()){ out.put(id, g.getName()); }
        }
        return out;
    }

    private String workflowName(String workflowId) {
        Workflow w = workflowMapper.selectById(workflowId);
        return w == null ? workflowId : w.getName();
    }

    private static String firstInput(String inputsJson) {
        try {
            Map<String, Object> m = JSON.parseObject(inputsJson == null ? "{}" : inputsJson);
            Object q = m.get("question");
            if (q == null && !m.isEmpty()){ q = m.values().iterator().next(); }
            return q == null ? "" : String.valueOf(q);
        } catch (Exception e) {
            return "";
        }
    }

    private static List<Object> parseList(String json) {
        try {
            return json == null || json.isBlank() ? List.of() : JSON.parseArray(json);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static Map<String, Object> parseMap(String json) {
        try {
            return json == null || json.isBlank() ? Map.of() : JSON.parseObject(json);
        } catch (Exception e) {
            return Map.of();
        }
    }

}
