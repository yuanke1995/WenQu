package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 统一 Run 记录：一次智能体执行的持久状态机（详情见 design/plans/Run状态机与人在回路架构方案.md）。 */
@Data
@TableName("c_ai_run")
public class Run {

    private String tenantId;

    @TableId(type = IdType.INPUT)
    private String runId;

    private String principalType;

    private String principalId;

    private String userId;

    private String apiKeyId;

    private String sessionId;

    private String agentId;

    private String source;

    private String status;

    private String waitingKind;

    private String waitingRef;

    private String parentRunId;

    private String idempotencyKey;

    private String leaseOwner;

    private LocalDateTime leaseUntil;

    private Long fencingToken;

    private LocalDateTime heartbeatAt;

    private LocalDateTime stopRequestedAt;

    private Long nextSeq;

    private String errorCode;

    private String errorMessage;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private LocalDateTime finishTime;
}
