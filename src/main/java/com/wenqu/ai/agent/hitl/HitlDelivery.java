package com.wenqu.ai.agent.hitl;

/**
 * 框架通道的投递结果：只回答「框架认不认这张卡、这次送没送进去」。
 * <p>与 {@link HitlOutcome} 分开：投递层不关心归属校验与 CONTINUED 收尾，
 * 裁决服务 {@link HitlCardService} 负责把三态翻成对外的闭合结果。
 */
public enum HitlDelivery {
    /** 已送进框架会话（本副本、跨副本或重启接回），本轮会接着跑 */
    DELIVERED,
    /** 会话仍忙 / 跨副本持有者未确认：卡片仍有效，可稍后重试 */
    BUSY,
    /** 框架里没有这张待办的唤醒句柄（已终态或已随进程丢失） */
    NOT_FOUND
}
