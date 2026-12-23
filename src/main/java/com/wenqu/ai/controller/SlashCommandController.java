package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.agent.slash.SlashCommandContext;
import com.wenqu.ai.agent.slash.SlashCommandResult;
import com.wenqu.ai.agent.slash.SlashCommandService;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SlashCommandExecuteRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.slash.SlashCommandVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 对话斜杠命令：目录下发与命令行执行。
 * <p>本类只做 HTTP 路由与 DTO 绑定；逻辑在 {@code agent.slash.SlashCommandService}。
 * 仅登录用户可用（API Key 被 SecurityConfig 的 Key 边界拒绝）。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/slash-commands")
@RequiredArgsConstructor
@Tag(name = "斜杠命令", description = "对话斜杠命令目录与执行")
public class SlashCommandController {

    private final SlashCommandService slashCommandService;

    @Operation(summary = "斜杠命令目录", description = "当前登录用户可用的服务端命令（requiresSession 命令无会话时不下发）")
    @Permission("chat:use")
    @GetMapping
    public ResultJson<List<SlashCommandVo>> catalog(
            @Parameter(description = "会话 ID（可空）")
            @RequestParam(value = "sessionId", required = false) String sessionId) {
        return ResultJson.ok(slashCommandService.catalog(
                new SlashCommandContext(RequestUser.uid(), sessionId)));
    }

    @Operation(summary = "执行斜杠命令", description = "line 为完整命令行（如 /team on）；"
            + "返回 {kind,text,effects}，业务失败以 kind=error 回传文案")
    @Permission("chat:use")
    @PostMapping("/execute")
    public ResultJson<SlashCommandResult> execute(@RequestBody SlashCommandExecuteRequest body) {
        return ResultJson.ok(slashCommandService.execute(
                new SlashCommandContext(RequestUser.uid(), body.sessionId()), body.line()));
    }
}
