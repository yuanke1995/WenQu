package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 外部回调投递记录（outbox）：每次出站先落行再发，进程死在投递中途，
 * 扫描任务按 {@code next_retry_at} 与租约把 pending 行补发出去，语义是至少一次
 * （接收方按 payload 里的事件编号 / turnId / messageId 幂等去重）。
 *
 * @author yuanke
 */
@Data
@TableName("c_ai_webhook_delivery")
public class WebhookDelivery {

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_SENDING = "sending";
    public static final String STATUS_SUCCESS = "success";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_EXHAUSTED = "exhausted";

    private String id;
    /** 归属租户（行级过滤随 c_ai_agent 同口径） */
    private String tenantId;
    /** 投递归属人（智能体主人；失败通知发给谁） */
    private String uid;
    private String agentId;
    /** 所属订阅（fan-out 后每订阅一行；唯一键的一部分） */
    private String subscriptionId;
    private String turnId;
    /** run.finished 的 runId（其它事件为 NULL） */
    private String runId;
    private String sessionId;
    /** 事件名（X-Wenqu-Event 头同源） */
    private String event;
    /** 事件 id（跨重试不变，接收方推荐的幂等键） */
    private String eventId;
    private String url;
    /** 出站 JSON 原文（重试时原样重发，不重算——同一笔投递内容恒定） */
    private String payload;
    /** pending / sending / success / failed / exhausted */
    private String status;
    /** 已尝试次数（含首发） */
    private Integer attempts;
    /** 下次重试时刻（pending 行的扫描判据） */
    private LocalDateTime nextRetryAt;
    private Integer lastStatus;
    private String lastError;
    /** 最近一次投递耗时（毫秒） */
    private Integer durationMs;
    /** 最近一次响应体片段（最多 1000 字） */
    private String responseBody;
    /** worker 抢占租约到期时刻（崩溃回收） */
    private LocalDateTime leaseUntil;
    /** 抢占 worker 标识 */
    private String claimedBy;
    /** 最近一次尝试时刻 */
    private LocalDateTime lastAttemptAt;
    private LocalDateTime createTime;
    private LocalDateTime finishTime;
}
