package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.vo.apikey.ApiKeyCreatedVo;
import com.wenqu.ai.vo.apikey.ApiKeyIdVo;
import com.wenqu.ai.vo.apikey.ApiKeyInsightsVo;
import com.wenqu.ai.vo.apikey.ApiKeyQuotaVo;
import com.wenqu.ai.vo.apikey.ApiKeyRevealVo;
import com.wenqu.ai.vo.apikey.ApiKeyRotatedVo;
import com.wenqu.ai.vo.apikey.ApiKeyRowVo;
import com.wenqu.ai.vo.apikey.ApiKeyScopesSetVo;
import com.wenqu.ai.vo.apikey.ApiKeyScopesVo;
import com.wenqu.ai.vo.apikey.ApiKeyToggleVo;
import com.wenqu.ai.vo.apikey.ApiKeyUpdateVo;
import com.wenqu.ai.dto.ApiKeyCreateRequest;
import com.wenqu.ai.dto.ApiKeyScopesRequest;
import com.wenqu.ai.dto.ApiKeyToggleRequest;
import com.wenqu.ai.dto.ApiKeyUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.apikeyapi.ApiKeyWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * API Key 管理接口（个人资产）：签发 / 列表 / 编辑 / 启停 / 删除 / 明文回显。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；编排在 service.apikeyapi.ApiKeyWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/api-key")
@RequiredArgsConstructor
@Tag(name = "API Key 管理", description = "对外开放问答能力的密钥签发与吊销")
public class ApiKeyController {

    private final ApiKeyWebService webService;

    @Operation(summary = "Key 列表", description = "不含明文与哈希，仅前缀与使用/过期状态；谁建归谁（只看得到自己签发的 Key）")
    @Permission("apikey:read")
    @GetMapping("/list")
    public ResultJson<List<ApiKeyRowVo>> list() {
        return webService.list();
    }

    @Operation(summary = "签发 Key", description = "返回明文 apiKey（此后可在列表点「眼睛」回显/复制——明文以部署密钥加密保管）。"


                                    + "body: {\"name\":\"…\",\"expireAt\":\"yyyy-MM-dd\","
                                            + "\"scopes\":[\"chat\",\"embedding\",…]}——"
                                            + "Key 恒以签发人本人身份发问。"
            + "scopes 省略=默认集（chat/embedding/kb.read/workflow.run，不含 kb.write）；非法名直接拒绝。"
            + "改密/资料/技能/MCP 配置等账号自服务面一律不从 Key 走")
    @Permission("apikey:write")
    @PostMapping
    public ResultJson<ApiKeyCreatedVo> create(@RequestBody ApiKeyCreateRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "设置能力范围", description = "body: {\"scopes\":"
            + " [\"chat\",\"embedding\",\"kb.read\",\"kb.write\",\"workflow.run\"]}——"
            + "整组替换；空数组=恢复默认集（除 kb.write 外全部）。收紧立即生效：v1 端点每次请求现读本字段。"
            + "可选值见 GET /api/ai/api-key/scopes")
    @Permission("apikey:write")
    @PutMapping("/{id}/scopes")
    public ResultJson<ApiKeyScopesSetVo> setScopes(@PathVariable("id") String id,
        @RequestBody ApiKeyScopesRequest body) {
        return webService.setScopes(id, body);
    }

    @Operation(summary = "scope 名册", description = "全部合法 scope 与默认集（签发/编辑弹窗的选项数据源，前端不硬编码名单）")
    @Permission("apikey:read")
    @GetMapping("/scopes")
    public ResultJson<ApiKeyScopesVo> scopes() {
        return webService.scopes();
    }

    @Operation(summary = "回显明文", description = "返回该 Key 的明文 apiKey（列表「眼睛」/复制按钮的数据源）；"
            + "仅创建者可回显，每次都落审计日志")
    @Permission("apikey:read")
    @GetMapping("/{id}/reveal")
    public ResultJson<ApiKeyRevealVo> reveal(@PathVariable("id") String id) {
        return webService.reveal(id);
    }

    @Operation(summary = "编辑 Key", description = "改用途名称与有效期（expireAt 缺省/空串=改为长期有效）。"
            + "绑定恒为签发人、不可改。body: {\"name\": \"…\", \"expireAt\": \"…\"}")
    @Permission("apikey:write")
    @PutMapping("/{id}")
    public ResultJson<ApiKeyUpdateVo> update(@PathVariable("id") String id, @RequestBody ApiKeyUpdateRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "启用/停用", description = "停用即吊销（保留记录便于审计）；body: {\"disabled\": true}")
    @Permission("apikey:write")
    @PutMapping("/{id}/disabled")
    public ResultJson<ApiKeyToggleVo> setDisabled(@PathVariable("id") String id,
        @RequestBody ApiKeyToggleRequest body) {
        return webService.setDisabled(id, body);
    }

    @Operation(summary = "授权 MCP 入口", description = "body: {\"mcpEnabled\": true}——允许该 Key 访问平台级 MCP 入口 /ai/mcp"
            + "（元工具集：知识检索 / 问答 / 列知识库 / 列智能体）。默认不授权；停用该 Key 时入口一并不可用")
    @Permission("apikey:write")
    @PutMapping("/{id}/mcp")
    public ResultJson<ApiKeyToggleVo> setMcpEnabled(@PathVariable("id") String id,
        @RequestBody ApiKeyToggleRequest body) {
        return webService.setMcpEnabled(id, body);
    }

    @Operation(summary = "轮换密钥", description = "旧明文立即作废，返回新明文（只此一次）；"
            + "Key 的归属、能力范围、有效期与用量台账保持不变，接入方只需换掉明文即可")
    @Permission("apikey:write")
    @PostMapping("/{id}/rotate")
    public ResultJson<ApiKeyRotatedVo> rotate(@PathVariable("id") String id) {
        return webService.rotate(id);
    }

    @Operation(summary = "删除 Key", description = "物理删除记录（不再需要时清理；日常吊销建议用停用）")
    @Permission("apikey:delete")
    @DeleteMapping("/{id}")
    public ResultJson<ApiKeyIdVo> delete(@PathVariable("id") String id) {
        return webService.delete(id);
    }

    @Operation(summary = "Key 配额与用量", description = "单把 Key 各配额维度的上限 / 已用 / 剩余 / 重置时间 / 来源（只读，"
            + "与 GET /api/ai/v1/me 的 quotas[] 同口径；仅创建者可看）")
    @Permission("apikey:read")
    @GetMapping("/{id}/quota")
    public ResultJson<ApiKeyQuotaVo> quota(@PathVariable("id") String id) {
        return webService.quota(id);
    }

    @Operation(summary = "接入漏斗", description = "签发 / 首调率 / 7 日留存 / 成功率 / 失败原因与端点热度；"
            + "只统计当前用户可见的 Key（Key 是个人资产），窗口 1–90 天")
    @Permission("apikey:read")
    @GetMapping("/insights")
    public ResultJson<ApiKeyInsightsVo> insights(@RequestParam(value = "days", defaultValue = "30") int days) {
        return webService.insights(days);
    }
}
