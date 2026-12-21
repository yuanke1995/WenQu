package com.wenqu.ai.service.ops;

import com.wenqu.ai.dto.TraceQuery;
import com.wenqu.ai.vo.trace.TraceChatDetailVo;
import com.wenqu.ai.vo.trace.TraceDismissVo;
import com.wenqu.ai.vo.trace.TraceLabelVo;
import com.wenqu.ai.vo.trace.TracePageVo;
import com.wenqu.ai.vo.trace.TracePoolPageVo;
import com.wenqu.ai.vo.trace.TraceSampleResultVo;
import com.wenqu.ai.vo.trace.TraceStatsVo;
import com.wenqu.ai.vo.trace.TraceWorkflowDetailVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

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

    private final TraceChatLogQueryService chatLogQueryService;
    private final TraceWorkflowRunQueryService workflowRunQueryService;
    private final TraceDetailService detailService;
    private final TraceSamplingService samplingService;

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
            return workflowRunQueryService.listWorkflowRuns(p, s, query.getKeyword(), query.getDays());
        }
        return chatLogQueryService.listChat(new TraceChatLogQueryService.ChatListQuery(
                p, s, query.getKeyword(), query.getHasCitation(),
                query.getRating(), query.getDays(), query.getAgentId()));
    }

    /** 对话型详情：日志 + 回答消息全过程（sources/toolCalls/tokens/timeline）+ 反馈 + 采样状态 */
    public TraceChatDetailVo chatDetail(String logId) {
        return detailService.chatDetail(logId);
    }

    /** 工作流型详情：run 全量（含 node_traces）+ 工作流名（运营视角不做归属校验，见类注释） */
    public TraceWorkflowDetailVo workflowDetail(String runId) {
        return detailService.workflowDetail(runId);
    }

    // --------------------------------------------------------------------------------------------------
    // 采样池（线上自动采样 → 标注 → 回流评测集）
    // --------------------------------------------------------------------------------------------------

    /**
     * 每日采样（ScheduleCenter 周期调用，间隔 trace.samplingIntervalMs，≤0 暂停；唯一键兜底幂等）：
     * ① 差评必采（近 24h 的 rating=0 反馈，能关联到日志的）；② 无引用采 N 条；③ 随机常规采 N 条。
     * 只收 <b>有 message_id 关联</b>的日志——存量行无关联键，标注时还原不了全过程，进池只有摘要没有价值。
     */
    public TraceSampleResultVo sampleDaily() {
        return samplingService.sampleDaily();
    }

    /** 采样池列表（status 空=全部） */
    public TracePoolPageVo pool(String status, int page, int size) {
        return samplingService.pool(status, page, size);
    }

    /**
     * 标注并回流评测集：期望命中的知识块至少 1 个（与差评样本「加入评估集」同门槛——
     * 评测的语义是"这些块应当被检索到"，空集没有可判定的期望）；回流成功才置 labeled。
     */
    public TraceLabelVo label(String id, List<String> knowledgeIds, String note) {
        return samplingService.label(id, knowledgeIds, note);
    }

    /** 忽略（不回流） */
    public TraceDismissVo dismiss(String id) {
        return samplingService.dismiss(id);
    }

    /** 池子概览（看板小卡）：各状态计数 + 最近入池时间 + 已进入体检的样本数 */
    public TraceStatsVo stats() {
        return samplingService.stats();
    }
}
