package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.model.Workflow;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流「自动化」配置：定时触发、终态回调、webhook 入站、事件订阅（从 {@link WorkflowService} 抽出）。
 *
 * <p>四块配置共用一条保存路径，但语义各不相同，必须同时成立：
 * <ul>
 *   <li><b>定时</b>只跑已发布版本，cron 保存前校验、next_run_at 当场算好；</li>
 *   <li><b>回调</b>地址出站前过 {@link com.wenqu.ai.util.OutboundWebhook#assertUrl}（内网拒绝），密钥只回「是否已设」；</li>
 *   <li><b>webhook</b> 令牌即凭证：关开关不删令牌（重新打开沿用，外部系统不必改配置），首次开启或显式重置才换新；</li>
 *   <li><b>事件订阅</b>只接受注册表里的类型，未知类型 fail-loud。</li>
 * </ul>
 *
 * <p>拆出来的理由：这是「配置面」的一组读写，与运行编排无关；混在一起时改一条校验要在执行代码里翻找。
 */
final class WorkflowAutomationService {

    /** 支持的事件类型注册表（新增源在此登记并由 WorkflowEventTriggerService 接线） */
    static final java.util.Set<String> EVENT_TYPES = java.util.Set.of("kb.docIndexed");

    /** 定时触发默认时区（与定时智能体任务同口径） */
    private static final String DEFAULT_SCHEDULE_ZONE = "Asia/Shanghai";

    private final WorkflowMapper workflowMapper;

    WorkflowAutomationService(WorkflowMapper workflowMapper) {
        this.workflowMapper = workflowMapper;
    }

    /**
     * 保存自动化配置（定时 + 回调 + webhook + 事件），仅管理权可改。
     * <p>
     * 定时只跑<b>已发布版本</b>——草稿变更不生效（与 API / 智能体触发同口径）；未发布时配置可保存，
     * 但触发时跳过并告警（让用户先把定时配好、发布后自然生效）。
     *
     * @param body {scheduleEnabled?, cron?, timezone?, callbackUrl?, callbackSecret?, webhookEnabled?,
     *             webhookResetToken?, eventTriggers?}
     */
    Map<String, Object> save(Workflow row, Map<String, Object> body) {
        Map<String, Object> in = body == null ? Map.of() : body;
        LambdaUpdateWrapper<Workflow> up = new LambdaUpdateWrapper<Workflow>()
                .eq(Workflow::getId, row.getId())
                .set(Workflow::getUpdateTime, LocalDateTime.now());
        applySchedule(row, in, up);
        applyCallback(in, up);
        applyWebhook(row, in, up);
        applyEventTriggers(in, up);
        workflowMapper.update(null, up);
        return config(row.getId());
    }

    /** 定时：启用必须有 cron；cron 保存前校验，next_run_at 当场算好。 */
    private static void applySchedule(Workflow row, Map<String, Object> body, LambdaUpdateWrapper<Workflow> up) {
        boolean enabled = asBool(body.get("scheduleEnabled"));
        String cron = asStr(body.get("cron"));
        if (enabled && (cron == null || cron.isBlank())) {
            throw new BizException("启用定时触发前请填写定时规则");
        }
        String tz = timezoneOf(row, body);
        if (cron != null && !cron.isBlank()) ScheduledJobService.validateCron(cron, tz);
        LocalDateTime next = enabled ? ScheduledJobService.nextRunAt(cron, tz, LocalDateTime.now()) : null;
        up.set(Workflow::getScheduleEnabled, enabled ? 1 : 0)
                .set(Workflow::getScheduleCron, cron == null || cron.isBlank() ? null : cron.trim())
                .set(Workflow::getScheduleTimezone, tz)
                .set(Workflow::getScheduleNextRunAt, next);
    }

    /** 时区：请求值 → 行上已存 → 默认值，逐级兜底。 */
    private static String timezoneOf(Workflow row, Map<String, Object> body) {
        String timezone = body.containsKey("timezone") ? asStr(body.get("timezone")) : null;
        if (timezone != null && !timezone.isBlank()) return timezone.trim();
        return row.getScheduleTimezone() == null ? DEFAULT_SCHEDULE_ZONE : row.getScheduleTimezone();
    }

    /** 回调地址/密钥：地址出站前校验，空串=清空；未传该键=不改。 */
    private static void applyCallback(Map<String, Object> body, LambdaUpdateWrapper<Workflow> up) {
        boolean setUrl = body.containsKey("callbackUrl");
        String callbackUrl = setUrl ? asStr(body.get("callbackUrl")) : null;
        if (setUrl && callbackUrl != null && callbackUrl.isBlank()) callbackUrl = null;
        if (callbackUrl != null) com.wenqu.ai.util.OutboundWebhook.assertUrl(callbackUrl);
        boolean setSecret = body.containsKey("callbackSecret");
        String secret = setSecret ? asStr(body.get("callbackSecret")) : null;
        if (setSecret && secret != null && secret.isBlank()) secret = null;
        if (setUrl) up.set(Workflow::getCallbackUrl, callbackUrl);
        if (setSecret) up.set(Workflow::getCallbackSecret, secret);
    }

    /**
     * webhook 入站：开关切换不删令牌（重新打开沿用，外部系统不必改配置）；
     * 首次开启或显式重置时才生成新令牌——令牌即凭证，轮换意味着外部系统必须同步改配置。
     */
    private static void applyWebhook(Workflow row, Map<String, Object> body, LambdaUpdateWrapper<Workflow> up) {
        boolean webhookOn = asBool(body.get("webhookEnabled"));
        String webhookToken = row.getWebhookToken();
        if (webhookOn && (webhookToken == null || webhookToken.isBlank() || asBool(body.get("webhookResetToken")))) {
            webhookToken = java.util.UUID.randomUUID().toString().replace("-", "");
        }
        up.set(Workflow::getWebhookEnabled, webhookOn ? 1 : 0);
        up.set(Workflow::getWebhookToken, webhookToken);
    }

    /** 事件订阅：未知类型 fail-loud（静默丢弃等于订阅了但永不触发）。 */
    private static void applyEventTriggers(Map<String, Object> body, LambdaUpdateWrapper<Workflow> up) {
        if (!body.containsKey("eventTriggers")) return;
        Object v = body.get("eventTriggers");
        List<Map<String, Object>> subs = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                String type = m.get("type") == null ? "" : String.valueOf(m.get("type")).trim();
                if (!EVENT_TYPES.contains(type)) {
                    throw new BizException("不支持的事件类型：" + type + "（可用：" + String.join(", ", EVENT_TYPES) + "）");
                }
                Map<String, Object> sub = new LinkedHashMap<>();
                sub.put("type", type);
                String kbId = m.get("kbId") == null ? "" : String.valueOf(m.get("kbId")).trim();
                if (!kbId.isEmpty()) sub.put("kbId", kbId);
                subs.add(sub);
            }
        }
        up.set(Workflow::getEventTriggers, subs.isEmpty() ? null : com.alibaba.fastjson2.JSON.toJSONString(subs));
    }

    /**
     * 自动化配置（密钥脱敏）：定时开关/cron/时区/下次执行 + 回调地址/是否已设密钥 + webhook/事件订阅。
     * 含回调地址，读取同样要管理权（调用方先校验）。
     */
    Map<String, Object> config(String id) {
        Workflow row = workflowMapper.selectById(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getId());
        m.put("scheduleEnabled", Integer.valueOf(1).equals(row.getScheduleEnabled()));
        m.put("cron", row.getScheduleCron());
        m.put("timezone", row.getScheduleTimezone());
        m.put("nextRunAt", row.getScheduleNextRunAt());
        m.put("callbackUrl", row.getCallbackUrl());
        m.put("callbackSecretSet", row.getCallbackSecret() != null && !row.getCallbackSecret().isBlank());
        // webhook（令牌明文回显——管理权已把关，外部系统配置时要从这里复制）+ 事件订阅
        m.put("webhookEnabled", Integer.valueOf(1).equals(row.getWebhookEnabled()));
        m.put("webhookToken", row.getWebhookToken());
        m.put("webhookPath", row.getWebhookToken() == null || row.getWebhookToken().isBlank()
                ? null : "/api/ai/v1/workflows/webhook/" + row.getWebhookToken());
        m.put("webhookPublished", "published".equals(row.getStatus()));
        m.put("eventTriggers", parseEventTriggers(row.getEventTriggers()));
        m.put("published", "published".equals(row.getStatus()));
        return m;
    }

    /** 解析 event_triggers JSON 列（坏数据按未订阅处理，不炸读取路径） */
    static List<Map<String, Object>> parseEventTriggers(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : com.alibaba.fastjson2.JSON.parseArray(json)) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> sub = new LinkedHashMap<>();
                    sub.put("type", String.valueOf(m.get("type")));
                    sub.put("kbId", m.get("kbId") == null ? "" : String.valueOf(m.get("kbId")));
                    out.add(sub);
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    static String asStr(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    static boolean asBool(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        return "true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o));
    }
}
