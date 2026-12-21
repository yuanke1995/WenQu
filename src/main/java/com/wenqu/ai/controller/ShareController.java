package com.wenqu.ai.controller;

import com.wenqu.ai.dto.HitlAskRequest;
import com.wenqu.ai.dto.HitlPlanApprovalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ShareChatRequest;
import com.wenqu.ai.dto.ShareFeedbackRequest;
import com.wenqu.ai.service.shareapi.ShareAttachmentFeedbackService;
import com.wenqu.ai.service.shareapi.ShareChatWebService;
import com.wenqu.ai.service.shareapi.SharePortalService;
import com.wenqu.ai.service.shareapi.ShareTurnControlService;
import com.wenqu.ai.service.shareapi.ShareVisitorHistoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.wenqu.ai.vo.chat.ChatRunStatusVo;
import com.wenqu.ai.vo.chat.ChatUploadedVo;
import com.wenqu.ai.vo.hitl.HitlAskCardsVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardsVo;
import com.wenqu.ai.vo.share.AgentShareInfoVo;
import com.wenqu.ai.vo.share.ShareSessionPageVo;
import com.wenqu.ai.vo.share.ShareVisitorClearedVo;
import com.wenqu.ai.vo.share.ShareVisitorSessionsVo;
import java.util.List;
import java.util.Map;

/**
 * 智能体公开分享（游客通道，免登录）：/s/{token} 前端页面的后端 API。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；门户/历史/对话/附件反馈/轮次控制/人在回路在 service.shareapi 下服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/share")
@RequiredArgsConstructor
@Tag(name = "智能体公开分享", description = "游客免登录与指定智能体对话（/s/{token}）")
public class ShareController {

    private final SharePortalService portalService;
    private final ShareVisitorHistoryService historyService;
    private final ShareChatWebService chatWebService;
    private final ShareAttachmentFeedbackService attachmentFeedbackService;
    private final ShareTurnControlService turnControlService;

    @Operation(summary = "会话只读分享", description = "按分享 token 取回会话标题与消息（只读，免登录）")
    @GetMapping("/session/{token}")
    public ResultJson<ShareSessionPageVo> sharedSession(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            HttpServletRequest httpRequest) {
        return portalService.sharedSession(token, httpRequest);
    }

    @Operation(summary = "分享信息", description = "token 换取智能体公开信息（名称/描述/图标 + 游客能力位与限额；不含提示词与知识库配置）")
    @GetMapping("/{token}/info")
    public ResultJson<AgentShareInfoVo> info(@Parameter(description = "分享令牌") @PathVariable("token") String token,
                           HttpServletRequest httpRequest) {
        return portalService.info(token, httpRequest);
    }

    @Operation(summary = "下载分享产物", description = "按分享 token 下载该会话的产物（凭会话内序号；停用即失效）")
    @GetMapping("/session/{token}/artifact")
    public ResponseEntity<Resource> downloadArtifact(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "会话内产物序号")
            @RequestParam("seq") int seq,
            HttpServletRequest httpRequest) {
        return portalService.downloadArtifact(token, seq, httpRequest);
    }

    @Operation(summary = "游客对话历史", description = "取游客自己会话的最近若干轮（刷新页面恢复用；只能取自己的会话）")
    @GetMapping("/{token}/history")
    public ResultJson<List<Map<String, Object>>> history(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "游客会话 ID")
            @RequestParam("sessionId") String sessionId,
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return historyService.history(token, sessionId, visitorId, httpRequest);
    }

    @Operation(summary = "游客历史会话", description = "列出该访客在此分享链接下的会话（按访客 uid + 智能体过滤，只返回自己的）")
    @GetMapping("/{token}/sessions")
    public ResultJson<ShareVisitorSessionsVo> sessions(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "访客 ID")
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return historyService.sessions(token, visitorId, httpRequest);
    }

    @Operation(summary = "清除游客会话", description = "删除该访客在此分享链接下的全部会话（公用电脑上的收尾动作；只作用于自己 uid 名下的数据）")
    @DeleteMapping("/{token}/sessions")
    public ResultJson<ShareVisitorClearedVo> clearSessions(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "访客 ID")
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return historyService.clearSessions(token, visitorId, httpRequest);
    }

    @Operation(summary = "游客对话", description = "免登录流式问答（SSE）：按发布者身份检索、游客受限工具集；按 IP 限频。"
            + "支持图片与文档附件（须发布者在公开发布里开启对应开关，未开启时带料请求一律拒绝而不是静默丢弃）")
    @PostMapping("/{token}/chat")
    public SseEmitter chat(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @RequestBody ShareChatRequest body,
            HttpServletRequest httpRequest) {
        return chatWebService.chat(token, body, httpRequest);
    }

    @Operation(summary = "游客上传附件", description = "上传文档类附件换 fileId（按访客隔离落盘、超临时件保留期后清理）；"
            + "需发布者开启「允许游客上传附件」，按 IP 限频")
    @ApiResponse(responseCode = "200", description = "返回 {fileId,name,mime,size}")
    @PostMapping("/{token}/attachment")
    public ResultJson<ChatUploadedVo> uploadAttachment(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            @Parameter(description = "附件文件")
            @RequestParam("file") MultipartFile file,
            HttpServletRequest httpRequest) {
        return attachmentFeedbackService.uploadAttachment(token, visitorId, file, httpRequest);
    }

    @Operation(summary = "游客提交回答反馈", description = "对某条回答 👍/👎（可选文字）；只能评价本访客会话内的消息，按 IP 限频")
    @PostMapping("/{token}/feedback")
    public ResultJson<String> feedback(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "{\"messageId\":\"消息ID\",\"visitorId\":\"访客ID\","
                    + "\"rating\":1|0,\"feedbackText\":\"可选\"}")
            @RequestBody ShareFeedbackRequest body,
            HttpServletRequest httpRequest) {
        return attachmentFeedbackService.feedback(token, body, httpRequest);
    }

    @Operation(summary = "游客接流·探测", description = "问这个访客的会话是否还有一轮在跑（分享页刷新/换设备前问一句）。")
    @GetMapping("/{token}/chat/run")
    public ResultJson<ChatRunStatusVo> guestRunStatus(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return turnControlService.guestRunStatus(token, sessionId, visitorId, httpRequest);
    }

    @Operation(summary = "游客接流", description = "把一条新的 SSE 通道挂到该访客这一会话正在跑的那一轮上。")
    @ApiResponse(responseCode = "200", description = "SSE 流式响应",
            content = @Content(mediaType = "text/event-stream"))
    @GetMapping("/{token}/chat/resume")
    public SseEmitter guestResumeChatTurn(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return turnControlService.guestResumeChatTurn(token, sessionId, visitorId, httpRequest);
    }

    @Operation(summary = "游客停止本轮", description = "叫停该访客这一会话正在跑的这一轮。")
    @PostMapping("/{token}/chat/stop")
    public ResultJson<String> guestStopChatTurn(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return turnControlService.guestStopChatTurn(token, sessionId, visitorId, httpRequest);
    }

    @Operation(summary = "游客回答提问卡", description = "回答 ask_user 下发的结构化提问：按「提问行 → 会话 → 访客」两跳认归属，答案送回正在阻塞的那一轮。")
    @PostMapping("/{token}/ask-user/{askId}")
    public ResultJson<String> guestAnswerAsk(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "提问 ID（ask_user 事件下发）")
            @PathVariable("askId") String askId,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            @RequestBody HitlAskRequest body,
            HttpServletRequest httpRequest) {
        return turnControlService.guestAnswerAsk(token, askId, visitorId, body, httpRequest);
    }

    @Operation(summary = "游客待答提问（恢复）", description = "刷新页面或换设备后按会话取回仍挂在 PENDING 的提问卡。")
    @GetMapping("/{token}/ask-user/pending")
    public ResultJson<HitlAskCardsVo> guestPendingAsks(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return turnControlService.guestPendingAsks(token, sessionId, visitorId, httpRequest);
    }

    @Operation(summary = "游客裁决计划卡", description = "批准/退回重出/继续对话/拒绝计划卡；归属按「卡片行 → 会话 → 访客」两跳认。")
    @PostMapping("/{token}/deep/plan-approval/{planApprovalId}")
    public ResultJson<String> guestResolvePlan(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "计划批准 ID（deep_plan_approval 事件下发）")
            @PathVariable("planApprovalId") String planApprovalId,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            @RequestBody HitlPlanApprovalRequest body,
            HttpServletRequest httpRequest) {
        return turnControlService.guestResolvePlan(token, planApprovalId, visitorId, body, httpRequest);
    }

    @Operation(summary = "游客待批计划（恢复）", description = "刷新或换设备后按会话取回仍挂在 PENDING 的计划卡（含版本链）。")
    @GetMapping("/{token}/deep/plan-approval/pending")
    public ResultJson<HitlPlanCardsVo> guestPendingPlans(
            @Parameter(description = "分享令牌")
            @PathVariable("token") String token,
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId,
            @Parameter(description = "访客 ID（客户端随机）")
            @RequestParam("visitorId") String visitorId,
            HttpServletRequest httpRequest) {
        return turnControlService.guestPendingPlans(token, sessionId, visitorId, httpRequest);
    }
}
