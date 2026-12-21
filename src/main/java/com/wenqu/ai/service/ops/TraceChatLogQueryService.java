package com.wenqu.ai.service.ops;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.QaFeedbackMapper;
import com.wenqu.ai.mapper.QaLogMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.QaFeedback;
import com.wenqu.ai.model.QaLog;
import com.wenqu.ai.vo.trace.TracePageVo;
import com.wenqu.ai.vo.trace.TraceRowVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import com.wenqu.ai.service.agents.PlatformAgentLookup;

/**
 * 统一执行 trace 的对话型列表查询（{@link TraceService#list} 的 chat 分支）。
 *
 * <p>从 {@link TraceService} 拆出，职责单一：组装 qa_log 查询条件、批量补评分与智能体名、
 * 转成 {@link TraceRowVo} 行。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TraceChatLogQueryService {

    private final QaLogMapper qaLogMapper;
    private final QaFeedbackMapper feedbackMapper;
    private final AgentMapper agentMapper;
    /** 平台共享单行（网页操作助手）跨租户解析：本租户的 in 查询扫不到它 */
    private final PlatformAgentLookup platformAgentLookup;

    /** 对话型 trace 列表查询条件。 */
    record ChatListQuery(int page, int size, String keyword,
                         Integer hasCitation, Integer rating, Integer days, String agentId) {
    }

    TracePageVo listChat(ChatListQuery query) {
        int page = query.page();
        int size = query.size();
        String keyword = query.keyword();
        Integer hasCitation = query.hasCitation();
        Integer rating = query.rating();
        Integer days = query.days();
        String agentId = query.agentId();
        LambdaQueryWrapper<QaLog> qw = new LambdaQueryWrapper<QaLog>();
        if (keyword != null && !keyword.isBlank()){ qw.like(QaLog::getQuestion, keyword.trim()); }
        if (hasCitation != null){ qw.eq(QaLog::getHasCitation, hasCitation); }
        if (agentId != null && !agentId.isBlank()){ qw.eq(QaLog::getAgentId, agentId); }
        if (days != null && days > 0){ qw.ge(QaLog::getCreatedAt, LocalDateTime.now().minusDays(days)); }
        // 评分筛选：反馈表按 rating 拿 messageIds（新日志才有 message_id 关联，存量行不参与评分筛选）
        if (rating != null && !applyRatingFilter(qw, rating)) {
            return new TracePageVo(List.of(), 0, page, size);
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
            rows.add(toChatRow(l, ratings, agentNames));
        }
        return new TracePageVo(rows, pg.getTotal(), page, size);
    }

    private boolean applyRatingFilter(LambdaQueryWrapper<QaLog> qw, int rating) {
        List<QaFeedback> fbs = feedbackMapper.selectList(new LambdaQueryWrapper<QaFeedback>()
                .eq(QaFeedback::getRating, rating).orderByDesc(QaFeedback::getCreatedAt).last("LIMIT 2000"));
        List<String> mids = fbs.stream().map(QaFeedback::getMessageId).filter(Objects::nonNull).toList();
        qw.in(!mids.isEmpty(), QaLog::getMessageId, mids);
        return !mids.isEmpty();
    }

    private TraceRowVo toChatRow(QaLog l, Map<String, Integer> ratings, Map<String, String> agentNames) {
        boolean linked = l.getMessageId() != null;
        String aid = l.getAgentId();
        return new TraceRowVo(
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
                null, null, null, null);
    }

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
}
