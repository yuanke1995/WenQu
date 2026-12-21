package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.RetrievalDebugRequestBody;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.user.UserConfigService;
import com.wenqu.ai.service.retrieval.RetrievalDebugService;
import com.wenqu.ai.util.RequestUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 检索调试：分步展示"关键词命中 → 向量命中 → 合并 → 重排 → 最终上下文 → 被排除"，
 * 用于排查"为什么答非所问"。
 * <p>
 * 本类只做 HTTP 路由与请求级个人配置覆盖的装载/清理（ThreadLocal 生命期属于请求边界）；
 * 检索链路编排在 {@link RetrievalDebugService}。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/debug")
@RequiredArgsConstructor
@Tag(name = "检索调试", description = "检索链路分步调试，排查召回问题")
public class RetrievalDebugController {

    private final RetrievalDebugService retrievalDebugService;
    private final ConfigService configService;
    private final UserConfigService userConfigService;

    @Operation(summary = "检索链路调试",
            description = "分步展示检索全链路：关键词命中、向量命中（含相似度分）、合并结果、重排结果、最终上下文（Top 8）、被排除的候选。用于排查召回质量问题。可选"
                    + " kbIds 限定库范围（对照实验/单库排查）；可选 agentId 按该智能体的资料范围与文档条件检索；可选 filter 直接指定过滤条件（优先于 agentId）；"
                            + "可选 sessionId + modelRef 真实跑一次追问改写，并按「改写词 + 原词」两路合并")
    @Permission("retrieval-debug:run")
    @PostMapping("/retrieval")
    public ResultJson<Map<String, Object>> debug(
            @Parameter(description = "{\"question\": \"检索问题\", \"kbIds\": [\"可选，限定库范围\"]}")
            @Valid @RequestBody RetrievalDebugRequestBody body) {
        // 个人覆盖按测试者身份装载：不装载的话面板判定与
        // "我自己聊天时实际会走什么"不符（重排模型归知识库、开关归智能体，按其覆盖判定）
        configService.putUserOverrides(userConfigService.overrides(RequestUser.uid()));
        try {
            return retrievalDebugService.debug(body);
        } finally {
            configService.clearUserOverrides();
        }
    }
}
