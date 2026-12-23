package com.wenqu.ai.agent.hitl;

/**
 * 人在回路裁决的闭合结果（借 DSH approval outcome 的思路）：入口层只按它翻译 HTTP 响应与文案，
 * 不自行猜「该走框架还是走旧通道」。除 {@link #GONE} 的孤儿行收口外，任何失败都不改数据库状态。
 */
public enum HitlOutcome {
    /** 已投递到框架，本轮会接着往下跑 */
    DELIVERED,
    /** 迟到作答（卡片已是 CONTINUED）：行已收尾，调用方把答案作为一条用户消息送进会话 */
    LATE_ANSWER,
    /** 会话正忙或跨副本持有者未确认：卡片仍有效，稍后可重试；本次未改任何状态 */
    BUSY_RETRY,
    /** 卡片不存在（或卡种不匹配） */
    NOT_FOUND,
    /** 非本轮裁决人 */
    FORBIDDEN,
    /** 已终态，或孤儿行（无框架句柄）已落 INTERRUPTED，幂等无操作 */
    GONE
}
