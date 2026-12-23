package com.wenqu.ai.service.eval;

import java.util.Map;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.model.RetrievalEvalSet;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.service.task.TaskEventHub;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 检索评估通知与配置指纹协作者：运行结束通知、下滑预警通知、库级配置指纹查询。
 *
 * <p>从 {@link RetrievalEvalRunner} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetrievalEvalNotifier {

    private final NotificationService notificationService;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final TaskEventHub eventHub;

    /** 异步运行终态事件：前端订阅状态流即可刷新，不再轮询。 */
    public void publishDone(String runId) {
        eventHub.publishEvalRun(runId, false, null);
    }

    /** 运行结束的站内通知（失败告警或完成通知）。 */
    public void notifyOutcome(RetrievalEvalRun run, Map<String, Object> metrics) {
        try {
            String title = switch (run.getStatus()) {
                case "succeeded" -> "检索评估完成";
                case "partial" -> "检索评估完成（部分组超时）";
                case "cancelled" -> "检索评估已取消";
                default -> "检索评估失败";
            };
            String content = "运行 " + shortId(run.getId()) + " · " + run.getTotal() + " 条，"
                    + (metrics.isEmpty() ? "无有效指标" : "基线 recall@5 " + metrics.getOrDefault("recall@5", "—")
                    + " / MRR " + metrics.getOrDefault("MRR", "—"))
                    + "。点击查看逐题结果。";
            notificationService.create(new NotificationService.NotifyCmd(run.getCreatedBy(),
                    "failed".equals(run.getStatus()) ? Notification.TYPE_EVAL_FAILED : Notification.TYPE_EVAL_DONE,
                    title, content, "eval", run.getId()));
        } catch (Exception e) {
            log.debug("[Eval] 站内通知发送失败（不影响收口）: {}", e.getMessage());
        }
    }

    /** P3：下滑通知带库名、评估集版本与 runId，点击通知直达运行详情。 */
    public void notifyDecline(RetrievalEvalSet set, RetrievalEvalRun run, Map<String, Object> report) {
        try {
            String scope = "全部知识库";
            if (set != null && set.getScopeKbId() != null && !set.getScopeKbId().isBlank()) {
                KnowledgeBase kb = knowledgeBaseMapper.selectById(set.getScopeKbId());
                scope = kb == null ? set.getScopeKbId() : kb.getName();
            }
            String version = set == null || set.getVersion() == null ? "—" : "v" + set.getVersion();
            String content = "知识库：" + scope + " · 评估集 " + version + " · "
                    + report.get("message") + "。点击查看本次运行。";
            notificationService.createForAdmins(new NotificationService.AdminNotice(Notification.TYPE_EVAL_DECLINE,
                    "检索质量下滑预警", content,
                    run == null ? null : "eval", run == null ? null : run.getId(),
                    set == null ? null : "eval:decline:" + set.getId()));
        } catch (Exception e) {
            log.debug("[Eval] 下滑通知发送失败（不影响体检收口）: {}", e.getMessage());
        }
    }

    /** P3：当前库级检索配置指纹（自动体检报告与看板对比共用）。 */
    public String configFingerprint(String scopeKbId) {
        return RetrievalEvalConfigFingerprint.of(scopeKbId, knowledgeBaseMapper);
    }

    private static String shortId(String id) {
        return id == null ? "—" : id.length() <= 8 ? id : id.substring(0, 8);
    }
}
