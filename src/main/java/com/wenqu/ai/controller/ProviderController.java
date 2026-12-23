package com.wenqu.ai.controller;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.ProviderBatchRequest;
import com.wenqu.ai.dto.ProviderEnabledRequest;
import com.wenqu.ai.dto.ProviderFetchRequest;
import com.wenqu.ai.dto.ProviderModelRequest;
import com.wenqu.ai.dto.ProviderReplaceRequest;
import com.wenqu.ai.dto.ProviderSaveRequest;
import com.wenqu.ai.dto.ProviderTestRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.provider.ProviderCheckService;
import com.wenqu.ai.service.provider.ProviderCommandService;
import com.wenqu.ai.service.provider.ProviderConnectionService;
import com.wenqu.ai.service.provider.ProviderQueryService;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.provider.ProviderClearedSessionsVo;
import com.wenqu.ai.vo.provider.ProviderGroupVo;
import com.wenqu.ai.vo.provider.ProviderMatrixGroupVo;
import com.wenqu.ai.vo.provider.ProviderModelRowVo;
import com.wenqu.ai.vo.provider.ProviderProbeVo;
import com.wenqu.ai.vo.provider.ProviderReasoningDialectVo;
import com.wenqu.ai.vo.provider.ProviderReasoningSuggestionVo;
import com.wenqu.ai.vo.provider.ProviderReferencesVo;
import com.wenqu.ai.vo.provider.ProviderRemoteModelVo;
import com.wenqu.ai.vo.provider.ProviderReplaceResultVo;
import com.wenqu.ai.vo.provider.ProviderRowVo;
import com.wenqu.ai.vo.provider.ProviderSavedVo;
import com.wenqu.ai.vo.provider.ProviderVerifyVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 模型供应商接口：供应商 CRUD + 远程拉取模型列表 + 可用模型清单。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；查询/写操作/核验/连通性测试在 service.provider 下四个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/provider")
@RequiredArgsConstructor
@Tag(name = "模型供应商", description = "供应商管理与模型库（OpenAI 兼容网关）")
public class ProviderController {

    private final ProviderQueryService queryService;
    private final ProviderCommandService commandService;
    private final ProviderCheckService checkService;
    private final ProviderConnectionService connectionService;

    @Operation(summary = "供应商列表", description = "按归属过滤：仅见自己登记的（数据按 userId 隔离）。apiKey 脱敏；"
            + "每行带 ownerUid/manageable。<b>已停用的行额外带 refCount</b>（仍有几处在用它的模型，含本人的会话级覆盖）"
            + "——停用不是终点，卡片要能持续提醒还剩几处没改干净；启用中的行不扫，省掉每页五张表的全量查询。"
            + "每行另带 modelBriefs（模型速览 chips）、核验字段（lastVerifiedAt/lastVerifyMs/verifyStatus/verifyMessage）"
            + "与 usage7d（近 7 天调用数）")
    @Permission("provider:read")
    @GetMapping
    public ResultJson<List<ProviderRowVo>> list() {
        return queryService.list();
    }

    @Operation(summary = "模型矩阵", description = "同一裸模型名跨供应商的同源登记分组（按请求者可见范围）："
            + "[{modelId, entries:[{providerId,providerName,ref,modelType,displayName,contextWindow,"
            + "modelEnabled,providerEnabled,quotaBlocked,verifyStatus,lastVerifyMs,calls7d}]}]，"
            + "同源家数多的在前。用于备份缺口识别与（三期）主备路由设置")
    @Permission("provider:read")
    @GetMapping("/matrix")
    public ResultJson<List<ProviderMatrixGroupVo>> matrix() {
        return queryService.matrix();
    }

    @Operation(summary = "主动核验单个供应商", description = "GET {baseUrl}/v1/models 免费探测并写回核验结果"
            + "（verify_status/last_verify_ms/last_verified_at；网关不提供 /v1/models 返回 404 记 unsupported，不记拒绝）。"
            + "检出额度问题时同步登记并通知归属人；"
            + "核验成功不清额度标记（/models 不花 token，不能当作已充值的证据）。返回 {verifyStatus,lastVerifyMs,verifyMessage}")
    @Permission("provider:write")
    @PostMapping("/{id}/verify")
    public CompletableFuture<ResultJson<ProviderVerifyVo>> verify(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id) {
        return ThreadPoolManager.future(() -> checkService.verify(id));
    }

    @Operation(summary = "批量核验供应商", description = "body: {ids:[...]}；逐条判权后并行探测（免费 /models）。"
            + "用于批量管理模式的「批量核验」；返回逐家结果列表")
    @Permission("provider:write")
    @PostMapping("/verify-batch")
    public CompletableFuture<ResultJson<List<ProviderVerifyVo>>> verifyBatch(
            @RequestBody ProviderBatchRequest body) {
        return ThreadPoolManager.future(() -> checkService.verifyBatch(body));
    }

    @Operation(summary = "核验陈旧项（页面打开时调用）", description = "对请求者可见、启用中且上次核验超过新鲜窗口"
            + "（从未核验或早于 10 分钟前）的供应商并行探测；刚核过的不重复打网关，开页代价与供应商数量无关。"
            + "返回本次实际核验的逐家结果（可能为空列表）")
    @Permission("provider:read")
    @PostMapping("/verify-stale")
    public CompletableFuture<ResultJson<List<ProviderVerifyVo>>> verifyStale() {
        return ThreadPoolManager.future(() -> checkService.verifyStale());
    }

    @Operation(summary = "引用批量替换", description = "body: {targetProviderId}；把仍引用本供应商的位置一次换成"
            + "目标供应商下的<b>同名模型</b>（目标未登记该启用模型的逐处失败并给原因，不静默换别的）。"
            + "只写请求者本人的资源；系统配置槽位与他人个人默认只列不写。返回 {replaced,failed,remaining}")
    @Permission("provider:write")
    @PostMapping("/{id}/replace-references")
    public ResultJson<ProviderReplaceResultVo> replaceReferences(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id,
            @RequestBody ProviderReplaceRequest body) {
        return commandService.replaceReferences(id, body);
    }

    @Operation(summary = "可用模型清单", description = "登录即可用（无需管理员）：按归属过滤后，enabled 供应商下 enabled"
                    + " 模型按供应商分组，预先拼好引用串 ref=providerId/modelId；type"
                            + " 过滤（chat/vision/embedding/rerank），期望 chat 时全模态 omni 一并入选（全模态本质是对话模型），不含 baseUrl/apiKey")
    @Permission("provider:read")
    @GetMapping("/available")
    public ResultJson<List<ProviderGroupVo>> available(
            @Parameter(description = "模型类型过滤（空=全部；支持逗号分隔多类型，如 vision,ocr；期望 chat 时"
                    + " omni 一并入选）") @RequestParam(value = "type", required = false) String type) {
        return queryService.available(type);
    }

    @Operation(summary = "新建供应商", description = "{\"name\":\"DeepSeek\","


                            + "\"icon\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com\","
                                    + "\"apiKey\":\"明文（保存时 RSA 加密）\","
                                    + "\"completionsPath\":\"可选\",\"embeddingsPath\":\"可选\",\"enabled\":true}。"
                                    + "谁建归谁：仅创建人可见可用")
    @Permission("provider:write")
    @PostMapping
    public ResultJson<ProviderSavedVo> create(@RequestBody ProviderSaveRequest body) {
        return commandService.create(body);
    }

    @Operation(summary = "更新供应商", description = "字段同新建；apiKey 留空或 **** 掩码表示不修改已存密钥。仅可改自己登记的")
    @Permission("provider:write")
    @PutMapping("/{id}")
    public ResultJson<ProviderSavedVo> update(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id,
            @RequestBody ProviderSaveRequest body) {
        return commandService.update(id, body);
    }

    @Operation(summary = "启用/停用供应商", description = "{\"enabled\":true|false}；停用后其模型不出现在可用清单。"
            + "普通用户仅可操作自己登记的。<b>停用不阻挡也不自动改引用</b>：前端停用成功后接着调 "
            + "{id}/references，把仍在用它的地方逐处引导去改")
    @Permission("provider:write")
    @PutMapping("/{id}/enabled")
    public ResultJson<String> setEnabled(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id,
            @RequestBody ProviderEnabledRequest body) {
        return commandService.setEnabled(id, body);
    }

    @Operation(summary = "删除供应商", description = "连同其模型登记一并删除；仍被智能体/用户偏好/系统配置引用时拒绝。普通用户仅可删自己登记的")
    @Permission("provider:delete")
    @DeleteMapping("/{id}")
    public ResultJson<String> delete(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id) {
        return commandService.delete(id);
    }

    @Operation(summary = "供应商被引用清单", description = "列出该供应商下模型当前被哪些位置引用（知识库向量/图谱/重排/解析模型、"
            + "文档图片理解模型、定时任务、工作流节点、个人默认模型、历史个人配置、系统配置槽位、游客对话模型、本人的历史会话覆盖），"
            + "每条带类型标签、可读名称、后果与跳转参数。用于额度不足/停用/删除前定位「该去改哪几处」；三处同一口径。返回 "
                            + "{total, editableCount, hasBlocking,"
                                    + " sessionOverrideCount, byKind, items:[{kind,label,name,id,hint,editable}]}")
    @Permission("provider:read")
    @GetMapping("/{id}/references")
    public ResultJson<ProviderReferencesVo> references(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id) {
        return queryService.references(id);
    }

    @Operation(summary = "清除指向该供应商的会话模型选择", description = "本人在聊天页里选过这个供应商下模型的会话，"
            + "停用/删除之后那些会话仍会每轮撞上「模型已停用」；这里一次清除它们的选择（清除后回到跟随各自的默认模型）。"
            + "只动本人自己的会话，返回 {cleared} 条数")
    @Permission("provider:write")
    @PostMapping("/{id}/clear-session-models")
    public ResultJson<ProviderClearedSessionsVo> clearSessionModels(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id) {
        return commandService.clearSessionModels(id);
    }

    @Operation(summary = "批量删除供应商", description = "body: {ids:[...]}；逐条按单条口径判权（仅可删自己登记的），"
            + "仍被引用的条目失败并带原因；返回 {succeeded:[id], failed:[{id,name,error}]}")
    @Permission("provider:write")
    @PostMapping("/batch-delete")
    public ResultJson<BatchResultVo> batchDelete(@RequestBody ProviderBatchRequest body) {
        return commandService.batchDelete(body);
    }

    @Operation(summary = "批量启用/停用供应商", description = "body: {ids:[...], enabled:true|false}；逐条按单条口径判权；"
            + "停用后其模型不出现在可用清单；返回 {succeeded:[id], failed:[{id,name,error}]}")
    @Permission("provider:write")
    @PostMapping("/batch-enabled")
    public ResultJson<BatchResultVo> batchEnabled(@RequestBody ProviderBatchRequest body) {
        return commandService.batchEnabled(body);
    }

    @Operation(summary = "供应商模型列表", description = "某供应商下已登记的模型（含类型/启停）；属管理动作，普通用户仅可查自己登记的")
    @Permission("provider:read")
    @GetMapping("/{id}/models")
    public ResultJson<List<ProviderModelRowVo>> models(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id) {
        return queryService.models(id);
    }

    @Operation(summary = "思考参数方言目录", description = "登记页下拉与占位值的唯一数据源：[{value, label,"
            + " effort(档位→内置 reasoning_effort 值), budget(档位→内置思考预算 token)}]。内置表随各家文档修正，前端不另抄一份")
    @Permission("provider:read")
    @GetMapping("/reasoning-dialects")
    public ResultJson<List<ProviderReasoningDialectVo>> reasoningDialects() {
        return queryService.reasoningDialects();
    }

    @Operation(summary = "按模型名判定思考方言与登记建议", description = "编辑弹窗里模型名一改就要重算「不点名时按谁下发」，"
                    + "判定与建议规则只在后端有一份；返回 {value, label, reasoningLevels, contextWindow,"
                            + " maxOutput, thinking, visionCapable}。窗口/输出/档位只是预填建议，保存前仍以登记值为准")
    @Permission("provider:read")
    @GetMapping("/reasoning-dialect")
    public ResultJson<ProviderReasoningSuggestionVo> reasoningDialect(@RequestParam("modelId") String modelId) {
        return queryService.reasoningDialect(modelId);
    }

    @Operation(summary = "批量保存供应商模型", description = "全量同步语义：[{modelId,"
                    + " modelType(chat/vision/embedding/rerank/audio/omni/other),"

                                    + " visionCapable(图片理解三态 1/0/auto),"
                                            + " toolCapable(工具调用三态 1/0/auto), thinking(auto/none/switchable/always), "
                                            + "reasoningLevels(思考强度档位数组), defaultReasoningLevel(默认强度，须在档位内), "
                                            + "reasoningParams(思考参数映射覆盖 {dialect,effort,budget}，缺省段跟随内置表), "
                                            + "displayName?, enabled?}]；不在清单中的已登记模型会被删除。普通用户仅可改自己登记的")
    @Permission("provider:write")
    @PutMapping("/{id}/models")
    public ResultJson<String> saveModels(
            @Parameter(description = "供应商ID")
            @PathVariable("id") String id,
            @RequestBody List<ProviderModelRequest> models) {
        return commandService.saveModels(id, models);
    }

    @Operation(summary = "远程拉取模型列表", description = "GET {baseUrl}/v1/models（Bearer"
                    + " 鉴权）获取网关模型候选，不入库；返回 [{modelId, guessedType(自动分类),"
                            + " guessVisionCapable(图片理解自动预填), contextWindow/maxOutput(按族预填建议), exists(已登记)}]。"
                                    + "providerId 传入时 apiKey 可用 **** 掩码（用库中真实 Key），但须对该供应商有管理权")
    @Permission("provider:write")
    @PostMapping("/models/fetch")
    public ResultJson<List<ProviderRemoteModelVo>> fetchModels(@RequestBody ProviderFetchRequest body) {
        return commandService.fetchModels(body);
    }

    @Operation(summary = "供应商连通性测试", description = "先测后存：用表单未保存值探测（modelType"
                    + " 决定探测方式：chat/vision/omni 发最小补全、embedding 发真实向量、rerank 探测服务、audio"
                            + " 探网关可达）；providerId 传入时 apiKey 可用掩码（用库中真实密钥），但须对该供应商有管理权")
    @Permission("provider:write")
    @PostMapping("/test")
    public ResultJson<ProviderProbeVo> test(@RequestBody ProviderTestRequest body) {
        return connectionService.test(body);
    }
}
