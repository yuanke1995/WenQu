package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.vo.chat.ChatRunStatusVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.chatsteerapi.ChatReconnectWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 断线重连：本类只做 HTTP 路由；逻辑在 service.chatsteerapi.ChatReconnectWebService。 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "断线重连", description = "运行中轮的探测与接流")
public class ChatReconnectController {

    private final ChatReconnectWebService webService;

    @Operation(summary = "断线重连·探测", description = "问这个会话是否还有一轮正在跑（只在内存里判，服务重启后没有）。"
            + "running=true 时前端再开一条 GET /chat/resume 接回这一轮。归属只认发起本轮的那个 uid："
            + "别人的会话既查不到有没有在跑，也接不走。")
    @Permission("chat:use")
    @GetMapping("/chat/run")
    public ResultJson<ChatRunStatusVo> chatRunStatus(
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId) {
        return webService.chatRunStatus(sessionId);
    }

    @Operation(summary = "断线重连接流", description = "把一条新的 SSE 通道挂到该会话正在跑的这一轮上："
            + "先送一条 snapshot 事件（到此刻为止已产出的正文/过程独白/思考/工具卡片/时间线/引用/产物/计划，"
            + "外加阶段文案与任务清单这类状态事件的最后一份），此后只送快照之后的增量事件，本轮收尾照常规送 done/error。"
            + "文本增量带 pos（该增量应用后的正文字符数）供前端去重。没有在跑、或不是本人发起的轮，"
            + "送 snapshot{running:false} 后立即关闭，前端按历史回显即可。")
    @ApiResponse(responseCode = "200", description = "SSE 流式响应",
            content = @Content(mediaType = "text/event-stream"))
    @Permission("chat:use")
    @GetMapping("/chat/resume")
    public SseEmitter resumeChatTurn(
            @Parameter(description = "会话 ID")
            @RequestParam("sessionId") String sessionId,
            HttpServletRequest httpRequest) {
        return webService.resumeChatTurn(sessionId, httpRequest);
    }

    @Operation(summary = "会话事件订阅（长期 SSE）", description = "页面打开期间保持一条会话级连接："
            + "首帧 snapshot（当前 seq、是否有轮在跑、是否需全量对账），之后推送轮次起止与团队/待确认变更，"
            + "断线重连带 afterSeq（或 Last-Event-ID）——与服务端 seq 不一致时 snapshot.resync=true。"
            + "只允许会话拥有者订阅。")
    @ApiResponse(responseCode = "200", description = "SSE 流式响应",
            content = @Content(mediaType = "text/event-stream"))
    @Permission("chat:use")
    @GetMapping("/session/{sessionId}/live")
    public SseEmitter sessionLive(
            @Parameter(description = "会话 ID") @PathVariable("sessionId") String sessionId,
            @Parameter(description = "客户端已收到的最后事件序号（可选）")
            @RequestParam(value = "afterSeq", required = false) Long afterSeq,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        Long after = afterSeq;
        if (after == null && lastEventId != null && !lastEventId.isBlank()) {
            try {
                after = Long.parseLong(lastEventId.trim());
            } catch (NumberFormatException ignored) {
                after = null;
            }
        }
        return webService.sessionLive(sessionId, after);
    }
}
