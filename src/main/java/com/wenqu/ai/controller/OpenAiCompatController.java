package com.wenqu.ai.controller;

import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.openapi.OpenApi;
import com.wenqu.ai.openapi.OpenApiScopes;
import com.wenqu.ai.service.openai.OpenAiCompatService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * OpenAI 兼容端点（对外能力第二批·管道层）：{@code POST /api/ai/v1/chat/completions} 与
 * {@code POST /api/ai/v1/responses}。
 * <p>
 * 外部项目用任意 OpenAI SDK 把 base_url 指到问渠、填上 API Key，就能以
 * {@code client.chat.completions.create(model="智能体id", messages=[...])} 的语义调用问渠智能体
 * ——这是「智能体作为能力出口嵌其他项目」的正式门面（与 /v1/workflows 同一 v1 命名空间、
 * 同一 API Key 通道）。
 * <p>
 * 本类只做 HTTP 路由；请求解析与 OpenAI 形状映射在
 * {@link com.wenqu.ai.service.openai.OpenAiCompatProtocol}，
 * 会话编排与流式收尾在 {@link OpenAiCompatService}。
 *
 * @author yuanke
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "OpenAI 兼容端点", description = "外部项目以 OpenAI SDK 语义调用问渠智能体")
public class OpenAiCompatController {

    private final OpenAiCompatService compatService;

    @Operation(summary = "Chat Completions（OpenAI 兼容）")
    @OpenApi(scope = OpenApiScopes.CHAT, summary = "Chat Completions（OpenAI 兼容）")
    @PostMapping("/api/ai/v1/chat/completions")
    public ResponseEntity<?> chatCompletions(@RequestBody JSONObject body) {
        return compatService.chatCompletions(body);
    }

    @Operation(summary = "Responses API（OpenAI 兼容）")
    @OpenApi(scope = OpenApiScopes.CHAT, summary = "Responses API（OpenAI 兼容）")
    @PostMapping("/api/ai/v1/responses")
    public ResponseEntity<?> responses(@RequestBody JSONObject body) {
        return compatService.responses(body);
    }
}
