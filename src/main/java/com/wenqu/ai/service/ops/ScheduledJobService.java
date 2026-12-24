package com.wenqu.ai.service.ops;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import com.wenqu.ai.vo.schedule.ScheduledJobBriefVo;
import com.wenqu.ai.vo.schedule.ScheduledJobOverviewVo;
import com.wenqu.ai.vo.schedule.ScheduledJobVo;
import com.wenqu.ai.vo.schedule.ScheduledRunVo;
import lombok.RequiredArgsConstructor;

/**
 * 定时执行智能体：用户自建的计划任务，到点后用「智能体 + 提示词」跑一次完整问答。
 * <p>
 * <b>关键实现选择</b>：执行时复用 {@link ChatService#chat} 这条**网页问答同款流水线**，
 * 用 {@link CollectingSseEmitter} 把 SSE 事件收进内存（没有浏览器连着的场景），而不是另写
 * 一条"非流式问答"——后者必然慢慢与主链路出现行为差异（引用编号、配图、产物、深度思考、
 * 工具调用、子代理编排），这正是要避免的。因此需要一次问答的其它场景（评估回放、对外 API）
 * 也可以照这个模式复用。
 * <p>
 * <b>与平台版的差异</b>（照搬语义、按本工程改造，不是逐字对齐）：
 * <ul>
 *   <li>任务可挂工作区（{@code workspace_id}）：结果会话、产物与沙盒工作目录随之落进该工作区，
 *       工作区因此能「自己按时间干活」；工作区被归档时联动停用、恢复时按快照还原；</li>
 *   <li>去掉统一请求队列 + worker 派发，改为直接调问答链路（本工程没有那套队列）；</li>
 *   <li>去掉 tool_approval_mode（本工程没有工具审批机制）；</li>
 *   <li>cron 用 Spring 自带的 {@link CronExpression}（5 段），不引 croniter 依赖；</li>
 *   <li>结果会话**一个任务一个**（历史执行追加在里面），平台版是每轮新建会话——后者会把
 *       会话列表刷满，而"这个任务历史都跑了什么"恰恰需要连起来看。</li>
 * </ul>
 * 调度：由 {@link com.wenqu.ai.schedule.ScheduleCenter} 的节拍任务调用 {@link #tick()}；
 * 扫描时先推进 {@code next_run_at} 再执行 ⇒ 单实例下天然防同一轮重复触发。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ScheduledJobService {

    /** 周期预览上限 */
    private static final int PREVIEW_MAX_COUNT = 10;

    private final ScheduledJobCrudService crudService;
    private final ScheduledJobDispatcher dispatcher;
    private final ScheduledJobOverviewService overviewService;

    @PreDestroy
    public void shutdownRetries() {
        dispatcher.shutdownRetries();
    }

    /** 我的任务列表（时间倒序），附最近一次执行状态、健康度与运行中标记 */
    public List<ScheduledJobVo> list(String uid) {
        return crudService.list(uid);
    }

    /** 按工作区过滤（workspaceId 为空 = 全部）；工作区页据此显示「这个工作区会自己跑的任务」 */
    public List<ScheduledJobVo> list(String uid, String workspaceId) {
        return crudService.list(uid, workspaceId);
    }

    public ScheduledJobVo detail(String uid, String id) {
        return crudService.detail(uid, id);
    }

    /**
     * 页头总览：今天还要跑什么、最近稳不稳、哪几个需要处理。
     * <p>统计口径与列表卡面同源（都基于同一次执行记录扫描），避免页头说 90%、卡片点阵却是 5/7。
     */
    public ScheduledJobOverviewVo overview(String uid) {
        return overviewService.overview(uid);
    }

    /** 周期预览：与调度器共用同一套 cron 解析，避免「预览 09:00、实际 09:01」 */
    public List<String> preview(String cron, String timezone, int count) {
        validateCron(cron, timezone);
        int n = Math.max(1, Math.min(count <= 0 ? 3 : count, PREVIEW_MAX_COUNT));
        List<String> out = new ArrayList<>(n);
        LocalDateTime cursor = LocalDateTime.now();
        for (int i = 0; i < n; i++) {
            LocalDateTime at = nextRunAt(cron, timezone, cursor);
            if (at == null) {
                break;
            }
            out.add(at.toString());
            cursor = at;
        }
        return out;
    }

    /** 跳过下一次：以 max(now, next_run_at) 为基准推进，不会因为「正好到期」而先补跑一轮 */
    public ScheduledJobVo skipNext(String uid, String id) {
        return crudService.skipNext(uid, id);
    }

    /** 撤销删除：恢复为停用态，由用户决定要不要重新启用（避免误删后又自动开跑） */
    public boolean restore(String uid, String id) {
        return crudService.restore(uid, id);
    }

    /**
     * 执行记录保留清理：超过保留期 + 每任务只留最近 100 条。
     * <p>结果会话不受影响——执行记录只是索引，正文仍在会话里。
     */
    public int purgeRuns() {
        return crudService.purgeRuns();
    }

    public ScheduledJobBriefVo create(String uid, Map<String, Object> body) {
        return crudService.create(uid, body);
    }

    public ScheduledJobBriefVo update(String uid, String id, Map<String, Object> body) {
        return crudService.update(uid, id, body);
    }

    public boolean delete(String uid, String id) {
        return crudService.delete(uid, id);
    }

    /** 启停：启用时重算下次执行时刻（从"现在"往后找，不会因为停机期间错过而立刻补跑） */
    public ScheduledJobBriefVo toggle(String uid, String id, boolean enabled) {
        return crudService.toggle(uid, id, enabled);
    }

    /**
     * 归档工作区时停用其下已启用的任务，并打快照标记。
     * <p>只停「归档那一刻还开着」的任务；用户自己停用的不碰——恢复时也只还原这一批，
     * 不会把用户特意停掉的任务擅自放跑。
     */
    public void pauseByArchive(String workspaceId) {
        crudService.pauseByArchive(workspaceId);
    }

    /**
     * 恢复工作区时还原被归档停用的任务（按快照标记）。
     * <p>下次执行时刻从「现在」重算——归档期间错过的轮次不补跑（与手动启停同口径）。
     */
    public void resumeByArchive(String workspaceId) {
        crudService.resumeByArchive(workspaceId);
    }

    /** 某任务的执行历史（最近 limit 条） */
    public List<ScheduledRunVo> runs(String uid, String jobId, int limit) {
        return crudService.runs(uid, jobId, limit);
    }

    /**
     * 节拍扫描：把到期的启用任务派发给线程池执行（不阻塞调度线程）。
     *
     * @return 本轮到期处理的用户任务数（0=空跑——无到期任务，调用方据此免落执行日志）
     */
    public int tick() {
        return dispatcher.tick();
    }

    /** 手动立即执行（异步：执行可能持续几十秒，接口立即返回，状态看执行历史） */
    public ScheduledJobVo runNow(String uid, String jobId) {
        return dispatcher.runNow(uid, jobId);
    }

    /** 校验 cron 与 timezone：**必须 5 段**（分 时 日 月 周）——与平台版口径一致（不接受含秒写法） */
    public static void validateCron(String cron, String timezone) {
        ScheduledJobCron.validateCron(cron, timezone);
    }

    /**
     * 下一次执行时刻：cron 按 timezone 解释，得到**绝对时刻**后转成系统默认时区表示
     * （库里的 DATETIME 与 {@code LocalDateTime.now()} 比较，必须同一时区口径）。
     */
    public static LocalDateTime nextRunAt(String cron, String timezone, LocalDateTime after) {
        return ScheduledJobCron.nextRunAt(cron, timezone, after);
    }
}
