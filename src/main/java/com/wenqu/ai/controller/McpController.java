package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.dto.McpAuditQuery;
import com.wenqu.ai.dto.McpBatchRequest;
import com.wenqu.ai.dto.McpEnabledRequest;
import com.wenqu.ai.dto.McpImportRequest;
import com.wenqu.ai.dto.McpInvokeRequest;
import com.wenqu.ai.dto.McpProbeRequest;
import com.wenqu.ai.dto.McpServerAddRequest;
import com.wenqu.ai.dto.McpServerUpdateRequest;
import com.wenqu.ai.dto.McpToolLabelRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.mcpapi.McpCallLogWebService;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.mcp.McpAuditPageVo;
import com.wenqu.ai.vo.mcp.McpAuditSummaryVo;
import com.wenqu.ai.vo.mcp.McpImportVo;
import com.wenqu.ai.vo.mcp.McpInvokeVo;
import com.wenqu.ai.vo.mcp.McpProbeVo;
import com.wenqu.ai.vo.mcp.McpSelfStatsVo;
import com.wenqu.ai.vo.mcp.McpServerSavedVo;
import com.wenqu.ai.vo.mcp.McpStatusVo;
import com.wenqu.ai.vo.mcp.McpToolLabelVo;
import com.wenqu.ai.vo.mcp.McpToolSchemaVo;
import com.wenqu.ai.service.mcpapi.McpWebService;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.util.RequestUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * MCP 外部工具管理接口：每个用户管自己登记的 Server（新增/编辑/启停/删除 + 连接状态/重连/探测）。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.mcpapi.McpWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/mcp")
@RequiredArgsConstructor
@Tag(name = "MCP 外部工具", description = "个人 MCP Server：增删改 / 连接状态 / 重连 / 测试")
public class McpController {

    private final McpWebService webService;
    private final McpCallLogWebService callLogWebService;
    private final TaskEventHub taskEventHub;

    @Operation(summary = "连接状态一览", description = "工具调用总开关 + 本人每个 server"
                    + " 的地址/类型/启停/连接状态/可用工具数（连接失败带原因）；立即返回，尚未连上的服务状态为"
                            + " connecting（后台建连中，前端轮询到收敛）；retryBroken=true 时先对未连上的服务补一次同步重连"
                                    + "（点「刷新」用，连接中的服务会跳过）；平台级服务全员只读可见，写操作仅管理员")
    @Permission("mcp:read")
    @GetMapping("/status")
    public ResultJson<McpStatusVo> status(@RequestParam(value = "retryBroken", required = false) Boolean retryBroken,
                             @RequestParam(value = "verifyOnline", required = false) Boolean verifyOnline,
                             @RequestParam(value = "withTools", required = false) Boolean withTools) {
        return webService.status(retryBroken, verifyOnline, withTools);
    }

    @Operation(summary = "连接状态流", description = "本人 MCP 连接状态变化推送（connecting → connected/failed 时刷新状态）")
    @Permission("mcp:read")
    @GetMapping(value = "/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter stream() {
        return taskEventHub.subscribe(TaskChannels.mcp(RequestUser.uid()));
    }

    @Operation(summary = "新增 MCP 服务", description = "body: {name, url, type?, enabled?,"
            + " headers?}；headers 为键值对象（整块 RSA 加密入库）；保存即尝试连接，失败不阻断（状态可在 /status 查看）")
    @Permission("mcp:write")
    @PostMapping("/servers")
    public ResultJson<McpServerSavedVo> add(@RequestBody McpServerAddRequest body) {
        return webService.add(body);
    }

    @Operation(summary = "编辑 MCP 服务", description = "body: {name?, url?, type?, enabled?,"
            + " headers?, clearHeaders?, mergeHeaders?, removedHeaderKeys?}；只传要改的字段。"
            + "headers 不传 = 保持原值，传对象 = 整块替换，clearHeaders=true = 清除凭据；"
            + "mergeHeaders=true = 逐键合并（headers 里值非空覆盖同名键、值空沿用已存值，removedHeaderKeys 删键，键名大小写不敏感）；改完自动重连")
    @Permission("mcp:write")
    @PutMapping("/servers/{id}")
    public ResultJson<McpServerSavedVo> update(@PathVariable("id") String id, @RequestBody McpServerUpdateRequest body,
                            HttpServletRequest request) {
        return webService.update(id, body, request);
    }

    @Operation(summary = "启停 MCP 服务", description = "body: {\"enabled\": true}；停用即断开连接且不再暴露其工具")
    @Permission("mcp:write")
    @PostMapping("/servers/{id}/enabled")
    public ResultJson<McpServerSavedVo> setEnabled(@PathVariable("id") String id, @RequestBody McpEnabledRequest body,
                                 HttpServletRequest request) {
        return webService.setEnabled(id, body, request);
    }

    @Operation(summary = "设置工具中文名", description = "body: {tool: 工具名, label: 中文名}；label 传空串 = 恢复展示原名。"
            + "MCP 工具的中文名只由用户手工维护（不自动翻译），只改自己的服务")
    @Permission("mcp:write")
    @PutMapping("/servers/{id}/tool-label")
    public ResultJson<McpToolLabelVo> setToolLabel(@PathVariable("id") String id, @RequestBody McpToolLabelRequest body,
                                   HttpServletRequest request) {
        return webService.setToolLabel(id, body, request);
    }

    @Operation(summary = "删除 MCP 服务", description = "连带关闭该连接（只删自己的）")
    @Permission("mcp:delete")
    @DeleteMapping("/servers/{id}")
    public ResultJson<McpServerSavedVo> delete(@PathVariable("id") String id, HttpServletRequest request) {
        return webService.delete(id, request);
    }

    @Operation(summary = "批量删除 MCP 服务", description = "body: {ids:[...]}；只删自己的（逐条按单条口径）；"
            + "返回 {succeeded:[id], failed:[{id,name,error}]}；删除后统一重建本人连接池")
    @Permission("mcp:delete")
    @PostMapping("/servers/batch-delete")
    public ResultJson<BatchResultVo> batchDelete(@RequestBody McpBatchRequest body, HttpServletRequest request) {
        return webService.batchDelete(body, request);
    }

    @Operation(summary = "批量启用/停用 MCP 服务", description = "body: {ids:[...], enabled:true|false}；逐条按单条口径"
            + "（停用即断开连接、不再暴露其工具）；返回 {succeeded:[id], failed:[{id,name,error}]}；改完统一重建本人连接池")
    @Permission("mcp:write")
    @PostMapping("/servers/batch-enabled")
    public ResultJson<BatchResultVo> batchEnabled(@RequestBody McpBatchRequest body, HttpServletRequest request) {
        return webService.batchEnabled(body, request);
    }

    @Operation(summary = "重连", description = "按当前配置重建本人的全部连接（改完通常已自动生效；此接口用于失败重试），立即返回、重建在后台进行，最终状态由 /status 轮询得到")
    @Permission("mcp:write")
    @PostMapping("/reload")
    public ResultJson<McpStatusVo> reload() {
        return webService.reload();
    }

    @Operation(summary = "重连单个 MCP 服务", description = "只按当前配置重建这一个服务（卡片「重连」按钮：远程抖动/卡"
            + " connecting/假绿时手动拉一把）；只动这一个，其余连接不受影响。立即返回，最终状态由 /status 轮询得到")
    @Permission("mcp:write")
    @PostMapping("/servers/{id}/reconnect")
    public ResultJson<McpStatusVo> reconnect(@PathVariable("id") String id) {
        return webService.reconnect(id);
    }

    @Operation(summary = "测试连接", description = "临时连接一个 MCP 服务（不落配置），返回是否可达与工具清单；用于\"先测再存\"。"
            + "headers 不传且给了 serverId 时，使用该服务已保存的凭据（编辑态回显只有键名，拿不到明文）；"
            + "mergeHeaders=true 且给了 serverId 时，按编辑弹窗的逐键合并口径（headers 值空沿用已存值、removedHeaderKeys 删键）先合并再测")
    @Permission("mcp:write")
    @PostMapping("/probe")
    public ResultJson<McpProbeVo> probe(@RequestBody McpProbeRequest body) {
        return webService.probe(body);
    }

    @Operation(summary = "批量导入 MCP 服务", description = "body: {servers:[{name,url,type?,headers?}]}；逐条按单条口径校验"
            + "（名称/地址/重名/配额），只重连一次；返回 {added:[{id,name}], skipped:[{name,reason}]}")
    @Permission("mcp:write")
    @PostMapping("/servers/import")
    public ResultJson<McpImportVo> importServers(@RequestBody McpImportRequest body) {
        return webService.importServers(body);
    }

    @Operation(summary = "工具入参 schema", description = "返回单个工具的 {name,label,description,inputSchema}；"
            + "优先读连接池的工具缓存，缓存未命中时对该服务发一次 listTools；服务未连接或工具不存在均报错")
    @Permission("mcp:read")
    @GetMapping("/servers/{id}/tools/{tool}/schema")
    public ResultJson<McpToolSchemaVo> toolSchema(@PathVariable("id") String id, @PathVariable("tool") String tool) {
        return webService.toolSchema(id, tool);
    }

    @Operation(summary = "工具试调用", description = "body: {args:{...}}；真实执行一次工具调用（审计照落）。"
            + "返回 {ok:true,resultText,durationMs} 或 {ok:false,error,durationMs}（业务失败不抛 5xx）；"
            + "每用户同时只允许一个试调用在跑")
    @Permission("mcp:write")
    @PostMapping("/servers/{id}/tools/{tool}/invoke")
    public ResultJson<McpInvokeVo> invokeTool(@PathVariable("id") String id, @PathVariable("tool") String tool,
                                 @RequestBody(required = false) McpInvokeRequest body) {
        return webService.invokeTool(id, tool, body);
    }

    @Operation(summary = "个人调用统计", description = "近 N 天（1..30，默认 7）本人的出站调用："
            + "总调用/成功/失败/平均耗时 + 按服务 + 按工具（Top 20）。只统计 channel=outbound 且 owner_uid=本人；"
            + "试调用同样计入；已删除服务的记录保留原服务名")
    @Permission("mcp:read")
    @GetMapping("/stats/self")
    public ResultJson<McpSelfStatsVo> selfStats(@RequestParam(value = "days", defaultValue = "7") Integer days) {
        return callLogWebService.selfStats(days);
    }

    @Operation(summary = "MCP 调用审计-明细", description = "两个方向的全量记录：入站（外部客户端调 /ai/mcp/{token} 与"
            + " /ai/mcp）与出站（模型调用用户接入的外部工具）。字段：渠道/工具/凭据指代/归属/IP/耗时/结果。仅管理员；按时间倒序分页，支持渠道/工具/结果筛选")
    @Permission("mcp:read")
    @GetMapping("/audit/logs")
    public ResultJson<McpAuditPageVo> auditLogs(McpAuditQuery query, HttpServletRequest httpRequest) {
        return callLogWebService.auditLogs(query, httpRequest);
    }

    @Operation(summary = "MCP 调用审计-汇总", description = "总调用/成功/失败/平均耗时 + 按工具×渠道分组统计（调用量倒序前 20；含出站渠道）。仅管理员")
    @Permission("mcp:read")
    @GetMapping("/audit/summary")
    public ResultJson<McpAuditSummaryVo> auditSummary(HttpServletRequest httpRequest) {
        return callLogWebService.auditSummary(httpRequest);
    }
}
