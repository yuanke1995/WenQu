package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ConfigProbeRequest;
import com.wenqu.ai.dto.ConfigResetRequest;
import com.wenqu.ai.dto.ConfigUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.configapi.ConfigAdminFacade;
import com.wenqu.ai.vo.config.ConfigTraceVo;
import com.wenqu.ai.service.configapi.ConfigPublicService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import com.wenqu.ai.vo.config.ConfigKeywordVo;
import com.wenqu.ai.vo.provider.ProviderProbeVo;

/**
 * 模型配置接口（配置界面）。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；管理面逻辑在 service.configapi.ConfigAdminFacade，
 * 公开运行时配置在 ConfigPublicService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/config")
@RequiredArgsConstructor
@Tag(name = "系统配置", description = "模型参数配置（保存即生效）")
public class ConfigController {

    private final ConfigAdminFacade adminFacade;
    private final ConfigPublicService publicService;

    @Operation(summary = "获取全量配置", description = "获取所有模型配置项（分组展示 + editable 标记；apiKey 脱敏显示）")
    @Permission("config:read")
    @GetMapping
    public ResultJson<Map<String, Object>> getConfig() {
        return adminFacade.getConfig();
    }

    @Operation(summary = "获取配置字段定义", description = "面板、字段（类型/范围/默认值/条件显隐/文案）")
    @Permission("config:read")
    @GetMapping("/schema")
    public ResultJson<Map<String, Object>> schema() {
        return adminFacade.schema();
    }

    @Operation(summary = "配置来源追踪（管理）",
            description = "不带 keys：回三处清单的对账结果（定义有而默认无 / 默认有而库里无行 / 存量值不合字段定义）。"
                    + "带 keys（逗号分隔）：逐键给出生效值、哪一层在说话、出厂默认、库里是否有行、这行值合不合定义，"
                    + "传 uid 时另给该成员的个人覆盖值。敏感项只回掩码。")
    @Permission("config:read")
    @GetMapping("/trace")
    public ResultJson<ConfigTraceVo> trace(
            @Parameter(description = "逗号分隔的配置键；留空=只回对账汇总")
            @RequestParam(value = "keys", required = false) String keys,
            @Parameter(description = "查这位成员的个人覆盖（可选）")
            @RequestParam(value = "uid", required = false) String uid,
            HttpServletRequest request) {
        return adminFacade.trace(keys, uid, request);
    }

    @Operation(summary = "获取前端运行时配置",
            description = "文档上传大小上限/支持格式、排障显示开关（chat.retrievalDebugEnabled）等（前端用，与后端业务配置一致）")
    @GetMapping("/public")
    public ResultJson<Map<String, Object>> publicConfig() {
        return publicService.publicConfig();
    }

    @Operation(summary = "探测 Meilisearch", description = "强制探测 Meilisearch /health，返回 available 供前端切换引擎前校验")
    @Permission("config:read")
    @GetMapping("/keyword/check")
    public ResultJson<ConfigKeywordVo> checkKeyword() {
        return adminFacade.checkKeyword();
    }

    @Operation(summary = "测试连通", description = "用传入的（未保存）配置真实探测模型网关或服务是否可达。"
            + "group=chat|vision|embedding|rerank|keyword|sandbox|webSearch；返回 {available, latencyMs, detail}")
    @Permission("config:manage")
    @PostMapping("/probe")
    public ResultJson<ProviderProbeVo> probe(
            @Parameter(description = "{\"group\":\"chat\",\"baseUrl\":\"..\","
                    + "\"apiKey\":\"..\",\"model\":\"..\",\"path\":\"..\"}")
            @RequestBody ConfigProbeRequest body) {
        return adminFacade.probe(body);
    }

    @Operation(summary = "保存配置", description = "保存可编辑的模型配置项（检索/解析参数等），保存即生效无需重启；*.apiKey 以"
            + " RSA 加密入库。业务模型已归属使用者：知识库绑定向量/解析视觉/检索重排模型，聊天模型走会话覆盖>个人默认。"
            + "提交里出现字段定义外的键时整笔拒绝（400 并点名该键），不会保存一半再返回成功")
    @Permission("config:manage")
    @PutMapping
    public ResultJson<Map<String, String>> updateConfig(
            @Parameter(description = "{\"chat\": {\"turnResumeWindowMinutes\":"
                    + " \"30\"}, \"session\": {\"maxHistory\": \"20\"}}")
            @RequestBody ConfigUpdateRequest body) {
        return adminFacade.updateConfig(body);
    }

    @Operation(summary = "恢复分组默认值",
            description = "将指定配置分组（chat/vision/chunk/parse/upload/retrieval/rerank/keyword/context/ratelimit）"
                    + "恢复为出厂默认。不触碰 embedding 组与各模型 API Key，防止误触发全量重嵌入/误清密钥")
    @Permission("config:manage")
    @PostMapping("/reset")
    public ResultJson<Map<String, String>> resetGroup(@Parameter(description = "{\"groups\": [\"chat\"]}")
                                 @RequestBody ConfigResetRequest body) {
        return adminFacade.resetGroup(body);
    }
}
