package com.wenqu.ai.service.ops;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.QaFeedbackMapper;
import com.wenqu.ai.mapper.QaLogMapper;
import com.wenqu.ai.mapper.TraceSampleMapper;
import com.wenqu.ai.model.QaFeedback;
import com.wenqu.ai.model.QaLog;
import com.wenqu.ai.model.TraceSample;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.trace.TraceDismissVo;
import com.wenqu.ai.vo.trace.TraceLabelVo;
import com.wenqu.ai.vo.trace.TracePoolPageVo;
import com.wenqu.ai.vo.trace.TracePoolRowVo;
import com.wenqu.ai.vo.trace.TraceSampleResultVo;
import com.wenqu.ai.vo.trace.TraceStatsVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.eval.RetrievalEvaluationService;

/**
 * Trace 采样池（线上自动采样 → 标注 → 回流评测集）。
 *
 * <p>从 {@link TraceService} 拆出，采样与标注口径不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TraceSamplingService {

    private final QaLogMapper qaLogMapper;
    private final QaFeedbackMapper feedbackMapper;
    private final TraceSampleMapper sampleMapper;
    private final RetrievalEvaluationService evalService;
    private final ConfigService configService;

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
}
