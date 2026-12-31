package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 工具执行审批记录（人在回路）：每次有副作用工具（沙盒/MCP）在 ask 模式下执行前，
 * 落一条 PENDING 记录；用户裁决或超时后更新为终态（APPROVED/REJECTED/TIMEOUT）。
 * <p>
 * 与内存 {@code PENDING_APPROVALS}（CompletableFuture，负责阻塞工具线程）并存：
 * 内存态是运行期唤醒机制，本表是持久化 + 审计 + 进程重启后可见性。两者都为真实需要，
 * 内存态不可省（工具线程必须被 Future 阻塞），本表补全"重启/刷新丢失审批、无审计"的缺口。
 *
 * @author yuanke
 */
@Data
@TableName("c_ai_tool_approval")
public class ToolApproval {

    /** 审批请求 ID（业务生成 UUID，与 SSE approval_required 事件下发的 approvalId 一致） */
    @TableId(type = IdType.INPUT)
    private String id;

    /** 归属会话 */
    private String sessionId;

    /** 待办归属类型：run（默认）或 workflow_run */
    private String ownerType;

    /** 待办归属 ID：runId 或 workflowRunId */
    private String ownerId;

    /** 归属 Run（兼容读写） */
    private String runId;

    /** 发起该轮问答的用户（仅本人可裁决） */
    private String userId;

    /**
     * 归属轮次（与 {@code c_ai_message.turn_id} 同源）：断线重连恢复卡片时靠它把卡挂回**它自己那一轮**
     * 的气泡，而不是笼统挂到最后一条助手气泡。
     * <p>可为 NULL：这一列补上之前的存量记录，以及工作流画布的审批（那是 run 的身份，不是问答轮次）。
     * 前端遇到 NULL 按原口径处理，不猜轮次。
     */
    private String turnId;

    /** 子助手分支的父会话：审批卡上翻后按父会话恢复/通知；NULL=顶层轮 */
    private String parentSessionId;

    /** 子助手分支的父轮：刷新恢复时把卡挂回父轮气泡；NULL=顶层轮 */
    private String parentTurnId;

    /** 待审批工具名（沙盒/MCP） */
    private String toolName;

    /** 状态: PENDING / APPROVED / REJECTED / TIMEOUT；提问卡另有 CONTINUED（前台等待结束、仍可答）与 ANSWERED */
    private String status;

    /** 工具入参摘要（截断 2000 字符，审计与回溯用；提问类记录存 {question,options} JSON） */
    private String requestArgs;

    /** 裁决内容：提问类（askUser）记录存用户所选/输入的答案；超时/忽略不代答时落给模型的「未作答」说明 */
    private String answer;

    /** 创建时间（挂起时刻） */
    private LocalDateTime createdAt;

    /** 裁决/超时时间 */
    private LocalDateTime resolvedAt;
}
