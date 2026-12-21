package com.wenqu.ai.controller;

import com.wenqu.ai.vo.chat.ChatStopTurnVo;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.dto.ChatStopRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.chat.ChatTurnLauncher;
import com.wenqu.ai.service.chatrunapi.ChatRunWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 问答一轮的生命周期：开轮（SSE）与停止。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；编排在 ChatTurnLauncher 与 service.chatrunapi.ChatRunWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "问答流", description = "SSE 流式问答、停止/插话、断线重连、每轮文件改动")
public class ChatRunController {

    private final ChatTurnLauncher launcher;
    private final ChatRunWebService runWebService;

    @Operation(summary = "SSE 流式问答",
            description = "发送问题（可含图片），通过 SSE 流式返回 AI回答。事件类型：thinking（深度思考增量）、"
                    + "thinking_done（思考结束）、token（文本增量）、image（图片 URL 列表）、done（引用来源/相关推荐/消息ID/思考全文）、"
                    + "error（错误信息）。按用户限频（ratelimit.chatPerMinute）")
    @ApiResponse(responseCode = "200", description = "SSE 流式响应",
            content = @Content(mediaType = "text/event-stream"))
    @Permission("chat:use")
    @PostMapping("/chat")
    public SseEmitter chat(@RequestBody @Valid ChatRequest request, HttpServletRequest httpRequest) {
        long receivedAtMs = System.currentTimeMillis();
        return launcher.launch(request, httpRequest, receivedAtMs);
    }

    @Operation(summary = "停止本轮", description = "服务端停止该会话正在运行的这一轮（生成中、工具执行中、"
            + "正等审批/作答/批准计划都能停）：掐断生成流、不再执行后续工具、已生成内容按「已停止本轮」落库，"
            + "并解开正在等待的人工裁决，使会话立刻可以发下一问。与前端断开连接不同——断开在等人作答时"
            + "的语义是后台继续跑完，这里是要它真的停。仅本轮发起者本人可停；没有在跑的轮或不是本人的轮"
            + "返回 stopped=false。")
    @Permission("chat:use")
    @PostMapping("/chat/stop")
    public ResultJson<ChatStopTurnVo> stopChatTurn(@RequestBody ChatStopRequest body) {
        return runWebService.stopChatTurn(body);
    }
}
