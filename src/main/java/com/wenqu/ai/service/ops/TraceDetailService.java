package com.wenqu.ai.service.ops;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.QaFeedbackMapper;
import com.wenqu.ai.mapper.QaLogMapper;
import com.wenqu.ai.mapper.TraceSampleMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.QaFeedback;
import com.wenqu.ai.model.QaLog;
import com.wenqu.ai.model.TraceSample;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.vo.trace.TraceChatDetailVo;
import com.wenqu.ai.vo.trace.TraceChatMessageVo;
import com.wenqu.ai.vo.trace.TraceFeedbackVo;
import com.wenqu.ai.vo.trace.TraceWorkflowDetailVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 统一执行 trace 的详情查询：对话型（日志 + 回答消息全过程 + 反馈 + 采样状态）与工作流型（run 全量）。
 *
 * <p>从 {@link TraceService} 拆出，保持详情展开口径不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TraceDetailService {

    private final QaLogMapper qaLogMapper;
    private final QaFeedbackMapper feedbackMapper;
    private final MessageMapper messageMapper;
    private final TraceSampleMapper sampleMapper;
    private final WorkflowRunMapper runMapper;
    private final WorkflowMapper workflowMapper;

    /** 对话型详情：日志 + 回答消息全过程（sources/toolCalls/tokens/timeline）+ 反馈 + 采样状态 */
    TraceChatDetailVo chatDetail(String logId) {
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
    TraceWorkflowDetailVo workflowDetail(String runId) {
        WorkflowRun r = runMapper.selectById(runId);
        if (r == null){ throw new BizException(404, "运行记录不存在"); }
        Workflow wf = workflowMapper.selectById(r.getWorkflowId());
        return new TraceWorkflowDetailVo("workflow", r,
                wf == null ? r.getWorkflowId() : wf.getName());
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
