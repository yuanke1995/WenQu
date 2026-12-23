package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 团队消息收件箱项（持久账本；UI 队列投影读这里）。
 * <p>状态机：{@code QUEUED}（待消费，含待写入/已写入框架 Redis inbox）→ {@code APPLIED}
 * （被框架 {@code InboxMiddleware} drain 进上下文）或 {@code DROPPED}（用户取消）；
 * {@code FAILED} 是重试耗尽/目标不可用的终态，界面可见原因。
 */
@Data
@TableName("c_ai_team_inbox_item")
public class TeamInboxItem {

    @TableId(type = IdType.INPUT)
    private String id;

    private String rootSessionId;

    private String targetSessionId;

    private String memberName;

    /** SPAWN / ASSIGN / MESSAGE / BROADCAST / TASK_SETTLED / PANEL */
    private String kind;

    private String sender;

    private String dedupKey;

    private String text;

    /** QUEUED / APPLIED / DROPPED / FAILED */
    private String status;

    private Integer inboxPushed;

    private String turnId;

    private Integer attempts;

    private String lastError;

    private LocalDateTime createdAt;

    private LocalDateTime appliedAt;

    private LocalDateTime updatedAt;
}
