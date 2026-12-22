package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.AgentBatchDeleteRequest;
import com.wenqu.ai.dto.AgentPreviewHttpToolsRequest;
import com.wenqu.ai.dto.AgentPublishRequest;
import com.wenqu.ai.dto.AgentRollbackRequest;
import com.wenqu.ai.dto.AgentSaveRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.agents.AgentCommandService;
import com.wenqu.ai.service.agents.AgentPublishService;
import com.wenqu.ai.service.agents.AgentQueryService;
import com.wenqu.ai.vo.agent.AgentAvailableVo;
import com.wenqu.ai.vo.agent.AgentBriefVo;
import com.wenqu.ai.vo.agent.AgentConfigDefaultsVo;
import com.wenqu.ai.vo.agent.AgentIdVo;
import com.wenqu.ai.vo.agent.AgentPermissionPresetVo;
import com.wenqu.ai.vo.agent.AgentPreviewHttpToolsVo;
import com.wenqu.ai.vo.agent.AgentPublishVo;
import com.wenqu.ai.vo.agent.AgentRollbackVo;
import com.wenqu.ai.vo.agent.AgentSetDefaultVo;
import com.wenqu.ai.vo.agent.AgentSubAgentVo;
import com.wenqu.ai.vo.agent.AgentToolCatalogVo;
import com.wenqu.ai.vo.agent.AgentVersionVo;
import com.wenqu.ai.vo.agent.AgentVo;
import com.wenqu.ai.vo.common.BatchResultVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 智能体配置接口：**用户可自建自管**。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；查询/命令/发布分享在 service.agents 下三个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/agent")
@RequiredArgsConstructor
@Tag(name = "智能体配置", description = "P3：4.1 Agent 配置——模型/知识库/工具/提示词打包成命名预设")
public class AgentController {

    private final AgentQueryService queryService;
    private final AgentCommandService commandService;
    private final AgentPublishService publishService;

    @Operation(summary = "智能体列表", description = "默认智能体在前；其余按创建时间倒序；所有人只返回自己创建的、内置问渠与显式共享给自己的"
            + "（数据按 userId 隔离）；每行带 manageable（是否可管理，供前端收起配置/共享/发布/删除入口）"
            + "与 published（公开发布中 1/0，供卡片标「已发布」）")
    @Permission("agent:read")
    @GetMapping("/list")
    public ResultJson<List<AgentVo>> list() {
        return queryService.list();
    }

    @Operation(summary = "对话页可用的智能体", description = "问答用户可读的精简列表（仅 id/name/description/model/isDefault），供对话页下拉选择；"
            + "不含提示词/知识库范围/工具开关等管理配置。该路径在问答用户白名单内")
    @GetMapping("/available")
    public ResultJson<List<AgentAvailableVo>> available() {
        return queryService.available();
    }

    @Operation(summary = "可读助手名称表", description = "本轮可咨询范围内的 id+名称（含子智能体，按可读性过滤）。"
            + "与 /available 的差别：那份剔除子智能体（不能当问答角色），而咨询清单包含它们——"
            + "前端还原「本轮咨询了谁」的徽标需要这一份，否则子智能体只能显示裸 id")
    @Permission("agent:read")
    @GetMapping("/consultable")
    public ResultJson<List<AgentBriefVo>> consultable() {
        return queryService.consultable();
    }

    @Operation(summary = "可委派的子智能体", description = "只返回 is_subagent=1 的智能体（id/name/description），供主智能体配置页勾选允许委派的对象")
    @Permission("agent:read")
    @GetMapping("/sub")
    public ResultJson<List<AgentSubAgentVo>> subAgents() {
        return queryService.subAgents();
    }

    @Operation(summary = "智能体默认值", description = "配置页各「跟随默认」项的当前生效值（子智能体执行档/"
            + "单轮工具步数/工具总闸/联网搜索/重排开关），均为枚举码、布尔与整数，不含地址与密钥")
    @Permission("agent:read")
    @GetMapping("/config-defaults")
    public ResultJson<AgentConfigDefaultsVo> configDefaults() {
        return queryService.configDefaults();
    }

    @Operation(summary = "能力名册", description = "返回平台已声明工具的 family/familyLabel/name/label/cardLabel，"
            + "供智能体配置页生成「指定内置工具」的可选项（中文名以工具注册中心为唯一来源）")
    @Permission("agent:read")
    @GetMapping("/tool-catalog")
    public ResultJson<List<AgentToolCatalogVo>> toolCatalog() {
        return queryService.toolCatalog();
    }

    @Operation(summary = "权限档位名册", description = "返回可选档位：code/label/summary/沙盒执行档/审批建议值，"
            + "以及 platformDefault（未选档时实际生效的那一档）")
    @Permission("agent:read")
    @GetMapping("/permission-presets")
    public ResultJson<List<AgentPermissionPresetVo>> permissionPresets() {
        return queryService.permissionPresets();
    }

    @Operation(summary = "HTTP 工具集导入预览", description = "body: {spec}（OpenAPI 3.x 的 JSON/YAML 文本）→"
                            + " {suggestedName, suggestedBaseUrl,"
                            + " ops:[{operationId,method,path,summary,hasBody,params,inputSchema}], warnings}")
    @Permission("agent:write")
    @PostMapping("/http-tools/preview")
    public ResultJson<AgentPreviewHttpToolsVo> previewHttpTools(@RequestBody AgentPreviewHttpToolsRequest body) {
        return commandService.previewHttpTools(body);
    }

    @Operation(summary = "新建智能体", description = "body 字段：name(必填)/icon(图标：wenqu=问渠品牌标（内置「问渠」专属，其它智能体不可用）/"
            + " emoji 字符，省略=默认展示)/"
            + "description/model/systemPrompt/knowledgeScope/knowledgeBaseIds/knowledgeTags/"
            + "knowledgeFilter(检索文档条件 JSON：{\"fileTypes\":[\"pdf\"],\"updatedWithinDays\":90}，空=不限)/"
            + "toolKnowledge/toolBuiltin/toolSkill/toolArtifact/toolMcp/toolWebsearch/toolHttp(1开0关，省略=继承)/"

                            + "httpTools(HTTP 工具集数组：[{name,baseUrl,timeoutMs,enabled,"
                            + "auth:{type,header,value},"
                            + "ops:[{operationId,method,path,summary,params,hasBody,inputSchema}]}]；"
            + "ops 由 /http-tools/preview 解析得出，auth.value 明文提交、服务端 JWE 加密落库)/"
            + "permissionPreset(权限档位 research/standard/autonomous，省略=跟随平台默认档)/"
            + "toolDeny(按名禁用的工具，逗号分隔；省略或空=不禁用)/"
            + "skills/mcps/builtinTools(具体项范围：省略=跟随全局、空串=不使用、逗号串=仅这些)/"
            + "isSubagent(1=子智能体)/subAgentIds(主智能体可委派的子智能体ID，空=不派遣)/isDefault；创建者=当前用户；"
            + "disabled(1=停用，新建一律为启用，忽略该字段)")
    @Permission("agent:write")
    @PostMapping
    public ResultJson<AgentVo> create(@RequestBody AgentSaveRequest body) {
        return commandService.create(body);
    }

    @Operation(summary = "编辑智能体", description = "仅更新 body 中出现的字段（icon：wenqu=问渠品牌标（内置「问渠」专属）/ emoji；内置智能体的名称不可修改）；"
            + "工具开关传 null 表示恢复继承；knowledgeFilter 为检索文档条件 JSON（fileTypes/updatedWithinDays，空=不限）；"
            + "httpTools 的 auth.value 留空=沿用旧凭据；"
            + "disabled(0/1) 为停用开关：停用后对话页不可选、@/委派不可用、分享链接失效，默认智能体不可停用；"
            + "仅创建者/被授权人/管理员可改")
    @Permission("agent:write")
    @PutMapping("/{id}")
    public ResultJson<AgentVo> update(@PathVariable("id") String id, @RequestBody AgentSaveRequest body) {
        return commandService.update(id, body);
    }

    @Operation(summary = "删除智能体", description = "物理删除；仅创建者/被授权人/管理员可删")
    @Permission("agent:delete")
    @DeleteMapping("/{id}")
    public ResultJson<AgentIdVo> delete(@PathVariable("id") String id) {
        return commandService.delete(id);
    }

    @Operation(summary = "配置版本列表", description = "每次保存落一版（人设/知识范围/工具集等调优字段快照），新→旧返回；"
            + "每版带 config（配置对象）、changes（与上一版的字段级差异 [{field,label,from,to}]）、"
            + "current（是否最新版记录）、identical（内容是否与当前配置一致）；仅可管理者可见")
    @Permission("agent:read")
    @GetMapping("/{id}/versions")
    public ResultJson<List<AgentVersionVo>> versions(@PathVariable("id") String id) {
        return commandService.versions(id);
    }

    @Operation(summary = "回滚配置到历史版本", description = "body: {version}——把该历史版本的调优字段重新应用，并落一版新快照（reason 记「回滚自 vX」）；"
            + "历史版本本身不被改写，回滚动作可再次回滚；仅可管理者可操作")
    @Permission("agent:write")
    @PostMapping("/{id}/rollback")
    public ResultJson<AgentRollbackVo> rollback(@PathVariable("id") String id, @RequestBody AgentRollbackRequest body) {
        return commandService.rollback(id, body);
    }

    @Operation(summary = "批量删除智能体", description = "body: {ids:[...]}；逐条按单条删除口径判权"
            + "（创建者/被授权人/管理员，内置智能体不可删）；返回 {succeeded:[id], failed:[{id,name,error}]}")
    @Permission("agent:delete")
    @PostMapping("/batch-delete")
    public ResultJson<BatchResultVo> batchDelete(@RequestBody AgentBatchDeleteRequest body) {
        return commandService.batchDelete(body);
    }

    @Operation(summary = "设为默认", description = "设为默认智能体（其余清零）；仅影响前端下拉预选，不自动强制应用。全局动作，仅管理员")
    @Permission("agent:admin")
    @PostMapping("/{id}/default")
    public ResultJson<AgentSetDefaultVo> setDefault(@PathVariable("id") String id) {
        return commandService.setDefault(id);
    }

    @Operation(summary = "查询公开分享配置", description = "返回 {enabled, mcpEnabled, guestImages,"
            + " guestFiles, token, modelRef, visitCount, lastVisitAt}；"
            + "未发布返回 enabled=false（仅可管理者可见）")
    @Permission("agent:publish")
    @GetMapping("/{id}/publish")
    public ResultJson<AgentPublishVo> getPublish(@PathVariable("id") String id) {
        return publishService.getPublish(id);
    }

    @Operation(summary = "发布/更新公开分享", description = "body: {enabled, mcpEnabled, guestImages,"
            + " guestFiles, modelRef, guestMcpServers}——开启后 /s/{token} 免登录可对话；"
            + "mcpEnabled=true 时同一个 token 兼作 MCP 端点 /ai/mcp/{token}（Streamable HTTP，供 Claude/Cursor 等接入）；"
            + "guestImages/guestFiles 分别控制访客能否发图、能否上传文档附件（默认都关）；"
            + "guestMcpServers 为游客可用的 MCP server 名单（须为发布者自己登记且启用的 server，空=关闭；"
            + "名单内 server 的工具对游客可见且免逐次审批）；"
            + "modelRef 为游客对话模型引用（须为自己可用的供应商模型，空=回退本人个人默认模型）；首次发布生成 token，此后不变。"
            + "游客能力收窄：沙盒/产物/MCP(未授权名单)/技能执行不暴露，检索可见性与默认模型按发布者执行")
    @Permission("agent:publish")
    @PostMapping("/{id}/publish")
    public ResultJson<AgentPublishVo> publish(@PathVariable("id") String id, @RequestBody AgentPublishRequest body) {
        return publishService.publish(id, body);
    }

    @Operation(summary = "撤销公开分享", description = "删除分享配置（链接立即失效）；重新发布会生成新 token")
    @Permission("agent:publish")
    @DeleteMapping("/{id}/publish")
    public ResultJson<String> revokePublish(@PathVariable("id") String id) {
        return publishService.revokePublish(id);
    }
}
