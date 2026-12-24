package com.wenqu.ai.service.ops;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.service.agents.PlatformAgentLookup;
import com.wenqu.ai.service.workspace.WorkspaceService;
import lombok.RequiredArgsConstructor;

/**
 * 定时任务创建/更新请求体解析与字段校验。
 */
@Component
@RequiredArgsConstructor
class ScheduledJobBodyApplier {

    /** 名称/提示词长度上限（与表列宽一致） */
    private static final int MAX_NAME = 100;
    private static final int MAX_PROMPT = 2000;
    private static final int MAX_RETRIES_CAP = 5;
    private static final int MIN_RETRY_INTERVAL_SEC = 10;
    private static final int MAX_RETRY_INTERVAL_SEC = 3600;
    private static final int MIN_TIMEOUT_SEC = 30;
    private static final int MAX_TIMEOUT_SEC = 86_400;
    private static final String NOTIFY_ALL = "all";
    private static final String NOTIFY_FAILURE = "failure";
    private static final String NOTIFY_NONE = "none";

    private final WorkspaceService projectService;
    private final AgentMapper agentMapper;
    private final PlatformAgentLookup platformAgentLookup;

    void applyBody(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Map<String, Object> input = body == null ? Map.of() : body;
        applyName(job, input, creating);
        applyPrompt(job, input, creating);
        applyWorkspace(job, input, creating);
        applyCron(job, input, creating);
        applyAgent(job, input);
        applyModelRef(job, input);
        applyNotifyOn(job, input, creating);
        applyMaxRetries(job, input, creating);
        applyRetryInterval(job, input, creating);
        applyTimeout(job, input);
        applyEndAt(job, input);
        applyDeepThink(job, input, creating);
        applyEnabled(job, input, creating);
        applyCreatingDefaults(job, creating);
    }

    private void applyName(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Object name = body.get("name");
        if (creating || name != null) {
            String n = str(name);
            if (n.isEmpty()) {
                throw new BizException("请填写任务名称");
            }
            job.setName(trimTo(n, MAX_NAME));
        }
    }

    private void applyPrompt(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Object prompt = body.get("prompt");
        if (creating || prompt != null) {
            String p = str(prompt);
            if (p.isEmpty()) {
                throw new BizException("请填写每轮发送给智能体的指令");
            }
            job.setPrompt(trimTo(p, MAX_PROMPT));
        }
    }

    private void applyWorkspace(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Object workspaceId = body.get("workspaceId");
        if (!creating && workspaceId == null) {
            return;
        }
        String pid = str(workspaceId).trim();
        if (pid.isEmpty()) {
            job.setWorkspaceId(null);
            return;
        }
        // fail-loud：绑一个不属于自己的工作区，等于让任务往别人的目录里写东西
        if (projectService.ownedOrNull(job.getUid(), pid) == null) {
            throw new BizException("工作区不存在或不属于你：" + pid);
        }
        // 归档=收工：不给已归档的工作区塞新任务（恢复后再绑）
        assertWorkspaceActive(job.getUid(), pid);
        job.setWorkspaceId(pid);
    }

    private void assertWorkspaceActive(String uid, String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return;
        }
        Workspace p = projectService.ownedOrNull(uid, workspaceId);
        if (p != null && Workspace.STATUS_ARCHIVED.equals(p.getStatus())) {
            throw new BizException("工作区已归档：恢复后才能新建/启用归属它的任务");
        }
    }

    private void applyCron(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Object cron = body.get("cron");
        if (!creating && cron == null) {
            return;
        }
        String c = ScheduledJobCron.normalizeCron(str(cron));
        String tz = body.get("timezone") != null ? str(body.get("timezone"))
                : (job.getTimezone() == null ? ScheduledJobCron.DEFAULT_ZONE : job.getTimezone());
        ScheduledJobCron.validateCron(c, tz);
        job.setCron(c);
        job.setTimezone(tz);
    }

    private void applyAgent(ScheduledJob job, Map<String, Object> body) {
        if (!body.containsKey("agentId")) {
            return;
        }
        String agentId = str(body.get("agentId"));
        if (!agentId.isEmpty() && resolveAgent(agentId) == null) {
            throw new BizException("指定的智能体不存在");
        }
        job.setAgentId(agentId.isEmpty() ? null : agentId);
    }

    private void applyModelRef(ScheduledJob job, Map<String, Object> body) {
        if (!body.containsKey("modelRef")) {
            return;
        }
        String ref = str(body.get("modelRef"));
        job.setModelRef(ref.isEmpty() ? null : ref);
    }

    private void applyNotifyOn(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Object notifyOn = body.get("notifyOn");
        if (!creating && notifyOn == null) {
            return;
        }
        String n = str(notifyOn).toLowerCase();
        if (n.isEmpty()) {
            n = NOTIFY_ALL;
        }
        if (!Set.of(NOTIFY_ALL, NOTIFY_FAILURE, NOTIFY_NONE).contains(n)) {
            throw new BizException("通知偏好只能是 all / failure / none");
        }
        job.setNotifyOn(n);
    }

    private void applyMaxRetries(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Object maxRetries = body.get("maxRetries");
        if (!creating && maxRetries == null) {
            return;
        }
        int v = intOr(maxRetries, 0);
        if (v < 0 || v > MAX_RETRIES_CAP) {
            throw new BizException("失败重试次数需在 0~" + MAX_RETRIES_CAP + " 之间");
        }
        job.setMaxRetries(v);
    }

    private void applyRetryInterval(ScheduledJob job, Map<String, Object> body, boolean creating) {
        Object retryInterval = body.get("retryIntervalSec");
        if (!creating && retryInterval == null) {
            return;
        }
        int v = intOr(retryInterval, 60);
        if (v < MIN_RETRY_INTERVAL_SEC || v > MAX_RETRY_INTERVAL_SEC) {
            throw new BizException("重试间隔需在 " + MIN_RETRY_INTERVAL_SEC + "~" + MAX_RETRY_INTERVAL_SEC + " 秒之间");
        }
        job.setRetryIntervalSec(v);
    }

    private void applyTimeout(ScheduledJob job, Map<String, Object> body) {
        if (!body.containsKey("timeoutSec")) {
            return;
        }
        Integer v = nullableInt(body.get("timeoutSec"));
        if (v != null && (v < MIN_TIMEOUT_SEC || v > MAX_TIMEOUT_SEC)) {
            throw new BizException("单轮超时需在 " + MIN_TIMEOUT_SEC + "~" + MAX_TIMEOUT_SEC + " 秒之间，留空跟随全局");
        }
        job.setTimeoutSec(v);
    }

    private void applyEndAt(ScheduledJob job, Map<String, Object> body) {
        if (!body.containsKey("endAt")) {
            return;
        }
        LocalDateTime v = parseDateTime(body.get("endAt"));
        if (v != null && !v.isAfter(LocalDateTime.now())) {
            throw new BizException("到期时间必须晚于当前时间");
        }
        job.setEndAt(v);
    }

    private void applyDeepThink(ScheduledJob job, Map<String, Object> body, boolean creating) {
        if (body.containsKey("deepThink")) {
            job.setDeepThink(bool(body.get("deepThink")) ? 1 : 0);
        } else if (creating) {
            job.setDeepThink(0);
        }
    }

    private void applyEnabled(ScheduledJob job, Map<String, Object> body, boolean creating) {
        if (body.containsKey("enabled")) {
            job.setEnabled(bool(body.get("enabled")) ? 1 : 0);
            // 显式改启停=用户意图，清掉归档快照标记——否则恢复工作区时会和用户的选择打架
            // （用户特意停掉的被擅自放跑，或特意开着的被再放跑一遍）
            job.setPausedByArchive(0);
        } else if (creating) {
            job.setEnabled(1);
        }
    }

    private void applyCreatingDefaults(ScheduledJob job, boolean creating) {
        if (!creating) {
            return;
        }
        if (job.getNotifyOn() == null) {
            job.setNotifyOn(NOTIFY_ALL);
        }
        if (job.getMaxRetries() == null) {
            job.setMaxRetries(0);
        }
        if (job.getRetryIntervalSec() == null) {
            job.setRetryIntervalSec(60);
        }
    }

    /** 解析任务绑定的智能体：本租户优先，平台共享单行（网页操作助手）在保留租户里，单独补取 */
    Agent resolveAgent(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return null;
        }
        Agent a = agentMapper.selectById(agentId);
        return a != null ? a : platformAgentLookup.find(agentId);
    }

    private static int intOr(Object o, int def) {
        if (o == null) {
            return def;
        }
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            throw new BizException("需要填写数字：" + o);
        }
    }

    private Integer nullableInt(Object o) {
        String s = str(o);
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            throw new BizException("需要填写数字：" + o);
        }
    }

    private static LocalDateTime parseDateTime(Object o) {
        String s = str(o);
        if (s.isEmpty()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (Exception e) {
            throw new BizException("时间格式不正确：" + s + "（示例 2026-12-31 18:00:00）");
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static boolean bool(Object o) {
        if (o == null) {
            return false;
        }
        if (o instanceof Boolean b) {
            return b;
        }
        return "true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o));
    }

    private static String trimTo(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
