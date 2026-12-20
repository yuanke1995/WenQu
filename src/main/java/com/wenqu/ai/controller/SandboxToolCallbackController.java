package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SandboxToolCallRequest;
import com.wenqu.ai.service.sandboxtoolapi.SandboxToolCallbackWebService;
import com.wenqu.ai.vo.ops.SandboxToolCallVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 沙盒脚本回调平台的回程（跨网络回调端点）。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；令牌解析、工具名册校验与守卫调用在 service.sandboxtoolapi 下服务。
 */
@Tag(name = "沙盒脚本回调", description = "run_code 在容器里回调本轮已挂载工具的回程（凭据为一次性运行令牌）")
@RestController
@RequestMapping("/api/ai/sandbox")
@RequiredArgsConstructor
public class SandboxToolCallbackController {

    private final SandboxToolCallbackWebService webService;

    @Operation(summary = "子调用一次本轮已挂载的工具",
            description = "凭据无效/过期 401；工具不在本轮名册、或被守卫挡下都返回 ok=false（不是 5xx）")
    @PostMapping("/tool-call")
    public ResultJson<SandboxToolCallVo> toolCall(
            @RequestHeader(name = "X-Run-Token", required = false) String runToken,
            @RequestBody SandboxToolCallRequest body) {
        return webService.toolCall(runToken, body);
    }
}
