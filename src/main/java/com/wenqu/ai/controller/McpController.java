package com.wenqu.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.McpCallLogMapper;
import com.wenqu.ai.model.McpCallLog;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.service.ConfigCryptoService;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.service.McpClientService;
import com.wenqu.ai.service.McpServerAdminService;
import com.wenqu.ai.service.McpToolLabelService;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.util.McpHeaders;
import com.wenqu.ai.util.RequestUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.wenqu.ai.security.Permission;

/**
 * MCP 外部工具管理接口：**每个用户管自己登记的 Server**（新增/编辑/启停/删除 + 连接状态/重连/探测）。
 *
 * <p>原先 server 列表是管理员在系统设置里维护的全局 JSON（{@code mcp.servers}）+ 全局总开关，
 * 既碰不到也属于别人的答链路；现在落到 {@code c_ai_user_mcp} 按 uid 隔离，
 * 连接池也按用户分池（{@link McpClientService}），取工具时只取本人名下的服务。
 * 归属一律取 {@link RequestUser#uid()}（来自登录令牌），不接受客户端自报的用户标识。
 *
 * <p>唯一保留的全局项是 {@code tool.enabled}（工具调用总开关）——它决定平台是否允许模型调用工具，
 * 与个人如何配置无关；在 {@code /status} 里回传，供界面提示。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/mcp")
@RequiredArgsConstructor
@Tag(name = "MCP 外部工具", description = "个人 MCP Server：增删改 / 连接状态 / 重连 / 测试")
public class McpController {

    private final McpClientService mcpClientService;
    private final McpToolLabelService labelService;
    private final ConfigService configService;
    private final McpCallLogMapper mcpCallLogMapper;
    private final AdminGuard adminGuard;
    private final ConfigCryptoService cryptoService;
    private final McpServerAdminService adminService;
    /** 试调用互斥：每 uid 同时只允许一个在跑（工具可能很慢，连点会把远端打爆） */
    private final Map<String, Boolean> invoking = new ConcurrentHashMap<>();

    @Operation(summary = "连接状态一览", description = "工具调用总开关 + 本人每个 server 的地址/类型/启停/连接状态/可用工具数（连接失败带原因）；立即返回，尚未连上的服务状态为 connecting（后台建连中，前端轮询到收敛）；retryBroken=true 时先对未连上的服务补一次同步重连（点「刷新」用，连接中的服务会跳过）；平台级服务全员只读可见，写操作仅管理员")
    @Permission("mcp:read")
    @GetMapping("/status")
    public ResultJson status(@RequestParam(value = "retryBroken", required = false) Boolean retryBroken,
                             // verifyOnline=true 才对已连接服务做在线校验（远程 listTools，慢）；只拿服务清单的
                             // 消费方（智能体页等）不传，默认只读最近已知状态——否则页面加载被远程 MCP 握手拖住
                             @RequestParam(value = "verifyOnline", required = false) Boolean verifyOnline,
                             // withTools=true：只补工具清单、不翻转连接状态（远程 listTools 但不判生死）。
                             // 工作流画布的 mcp 节点要列工具供选，纯本地档 tools 恒为空会让下拉选不出工具
                             @RequestParam(value = "withTools", required = false) Boolean withTools) {
        String uid = RequestUser.uid();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("toolsEnabled", configService.getBoolean("tool.enabled"));
        if (Boolean.TRUE.equals(retryBroken)) mcpClientService.retryBroken(uid);
        // 平台级服务（如浏览器操作）对全员只读可见：普通用户也要能在 MCP 面板看到它、在智能体里选用；
        // 改地址/停用等写路径仍由 writable() 收给管理员。
        data.put("servers", mcpClientService.serverStatuses(uid, Boolean.TRUE.equals(verifyOnline),
                Boolean.TRUE.equals(withTools)));
        return ResultJson.ok(data);
    }

    @Operation(summary = "新增 MCP 服务", description = "body: {name, url, type?, enabled?, headers?}；headers 为键值对象（整块 RSA 加密入库）；保存即尝试连接，失败不阻断（状态可在 /status 查看）")
    @Permission("mcp:write")
    @PostMapping("/servers")
    public ResultJson add(@RequestBody Map<String, Object> body) {
        UserMcp row = adminService.add(text(body, "name"), text(body, "url"), text(body, "type"),
                body.get("enabled") == null ? null : Boolean.TRUE.equals(body.get("enabled")), body.get("headers"));
        return ResultJson.ok(Map.of("id", row.getId(), "name", row.getName()));
    }

    @Operation(summary = "编辑 MCP 服务", description = "body: {name?, url?, type?, enabled?, headers?, clearHeaders?, mergeHeaders?, removedHeaderKeys?}；只传要改的字段。"
            + "headers 不传 = 保持原值，传对象 = 整块替换，clearHeaders=true = 清除凭据；"
            + "mergeHeaders=true = 逐键合并（headers 里值非空覆盖同名键、值空沿用已存值，removedHeaderKeys 删键，键名大小写不敏感）；改完自动重连")
    @Permission("mcp:write")
    @PutMapping("/servers/{id}")
    public ResultJson update(@PathVariable("id") String id, @RequestBody Map<String, Object> body,
                            HttpServletRequest request) {
        UserMcp row = adminService.update(writable(id, request), body);
        return ResultJson.ok(Map.of("id", row.getId(), "name", row.getName()));
    }

    @Operation(summary = "启停 MCP 服务", description = "body: {\"enabled\": true}；停用即断开连接且不再暴露其工具")
    @Permission("mcp:write")
    @PostMapping("/servers/{id}/enabled")
    public ResultJson setEnabled(@PathVariable("id") String id, @RequestBody Map<String, Object> body,
                                 HttpServletRequest request) {
        UserMcp row = adminService.setEnabled(writable(id, request), Boolean.TRUE.equals(body.get("enabled")));
        return ResultJson.ok(Map.of("id", row.getId(), "enabled", Integer.valueOf(1).equals(row.getEnabled())));
    }

    @Operation(summary = "设置工具中文名", description = "body: {tool: 工具名, label: 中文名}；label 传空串 = 恢复展示原名。"
            + "MCP 工具的中文名只由用户手工维护（不自动翻译），只改自己的服务")
    @Permission("mcp:write")
    @PutMapping("/servers/{id}/tool-label")
    public ResultJson setToolLabel(@PathVariable("id") String id, @RequestBody Map<String, Object> body,
                                   HttpServletRequest request) {
        UserMcp row = writable(id, request);
        String tool = text(body, "tool");
        String stored = labelService.save(row, tool, text(body, "label"));
        String bare = tool.strip();
        return ResultJson.ok(Map.of("id", row.getId(), "tool", bare,
                "label", stored == null ? bare : stored));
    }

    @Operation(summary = "删除 MCP 服务", description = "连带关闭该连接（只删自己的）")
    @Permission("mcp:delete")
    @DeleteMapping("/servers/{id}")
    public ResultJson delete(@PathVariable("id") String id, HttpServletRequest request) {
        adminService.delete(writableDeletable(id, request));
        return ResultJson.ok(Map.of("id", id));
    }

    // --------------------------------------------------------------------------------------------------
    // 批量操作：逐条执行、部分成功是批量的固有语义——失败条目逐条带原因（结构收口在 BatchResults）；
    // 连接池按 uid 整体重建一次（复用单条删除/启停后的 reload 语义，不做 N 次重建）
    // --------------------------------------------------------------------------------------------------

    @Operation(summary = "批量删除 MCP 服务", description = "body: {ids:[...]}；只删自己的（逐条按单条口径）；"
            + "返回 {succeeded:[id], failed:[{id,name,error}]}；删除后统一重建本人连接池")
    @Permission("mcp:delete")
    @PostMapping("/servers/batch-delete")
    public ResultJson batchDelete(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        List<String> ids = BatchResults.parseIds(body);
        if (ids.isEmpty()) return ResultJson.error("请先选择要删除的服务");
        return ResultJson.ok(adminService.batchDelete(ids, id -> writableDeletable(id, request)));
    }

    @Operation(summary = "批量启用/停用 MCP 服务", description = "body: {ids:[...], enabled:true|false}；逐条按单条口径"
            + "（停用即断开连接、不再暴露其工具）；返回 {succeeded:[id], failed:[{id,name,error}]}；改完统一重建本人连接池")
    @Permission("mcp:write")
    @PostMapping("/servers/batch-enabled")
    public ResultJson batchEnabled(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        List<String> ids = BatchResults.parseIds(body);
        boolean on = Boolean.TRUE.equals(body.get("enabled"));
        if (ids.isEmpty()) return ResultJson.error("请先选择要操作的服务");
        return ResultJson.ok(adminService.batchEnabled(ids, on, id -> writable(id, request)));
    }

    @Operation(summary = "重连", description = "按当前配置重建本人的全部连接（改完通常已自动生效；此接口用于失败重试），立即返回、重建在后台进行，最终状态由 /status 轮询得到")
    @Permission("mcp:write")
    @PostMapping("/reload")
    public ResultJson reload() {
        String uid = RequestUser.uid();
        mcpClientService.reload(uid);
        return status(null, null, null); // 重连刚整池重建过，无需再补重连
    }

    @Operation(summary = "重连单个 MCP 服务", description = "只按当前配置重建这一个服务（卡片「重连」按钮：远程抖动/卡 connecting/假绿时手动拉一把）；只动这一个，其余连接不受影响。立即返回，最终状态由 /status 轮询得到")
    @Permission("mcp:write")
    @PostMapping("/servers/{id}/reconnect")
    public ResultJson reconnect(@PathVariable("id") String id) {
        UserMcp row = visible(id); // 不存在或不是本人的按不存在处理（fail-closed）；平台行谁都能重连自己那条连接
        mcpClientService.reconnect(RequestUser.uid(), row);
        return status(null, null, null); // 刚触发单服务重连，无需再补重连
    }

    @Operation(summary = "测试连接", description = "临时连接一个 MCP 服务（不落配置），返回是否可达与工具清单；用于\"先测再存\"。"
            + "headers 不传且给了 serverId 时，使用该服务已保存的凭据（编辑态回显只有键名，拿不到明文）；"
            + "mergeHeaders=true 且给了 serverId 时，按编辑弹窗的逐键合并口径（headers 值空沿用已存值、removedHeaderKeys 删键）先合并再测")
    @Permission("mcp:write")
    @PostMapping("/probe")
    public ResultJson probe(@RequestBody Map<String, Object> body) {
        // 是否「显式给了 headers」要和「给了但为空」分开：后者是明确不带凭据（清除后测试），
        // 前者没给才回落到已保存凭据（编辑态回显只有键名，拿不到明文）
        boolean headersExplicit = body.containsKey("headers");
        String headersJson = headersExplicit ? McpHeaders.normalize(body.get("headers")) : null;
        String serverId = text(body, "serverId");
        if (Boolean.TRUE.equals(body.get("mergeHeaders")) && serverId != null && !serverId.isBlank()) {
            UserMcp row = visible(serverId);
            headersJson = McpHeaders.merge(cryptoService.decrypt(row.getHeaders()),
                    body.get("headers"), body.get("removedHeaderKeys"));
            headersExplicit = true; // 合并结果为 null = 明确不带凭据（与「清除后测试」同义）
        }
        return ResultJson.ok(mcpClientService.probe(text(body, "url"), text(body, "type"), headersJson,
                headersExplicit, RequestUser.uid(), serverId));
    }

    @Operation(summary = "批量导入 MCP 服务", description = "body: {servers:[{name,url,type?,headers?}]}；逐条按单条口径校验"
            + "（名称/地址/重名/配额），只重连一次；返回 {added:[{id,name}], skipped:[{name,reason}]}")
    @Permission("mcp:write")
    @PostMapping("/servers/import")
    public ResultJson importServers(@RequestBody Map<String, Object> body) {
        Object raw = body.get("servers");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new BizException("没有可导入的服务");
        }
        return ResultJson.ok(adminService.importServers(list));
    }

    // ==================== 工具试调用 / 个人调用统计 ====================

    @Operation(summary = "工具入参 schema", description = "返回单个工具的 {name,label,description,inputSchema}；"
            + "优先读连接池的工具缓存，缓存未命中时对该服务发一次 listTools；服务未连接或工具不存在均报错")
    @Permission("mcp:read")
    @GetMapping("/servers/{id}/tools/{tool}/schema")
    public ResultJson toolSchema(@PathVariable("id") String id, @PathVariable("tool") String tool) {
        UserMcp row = visible(id);
        return ResultJson.ok(mcpClientService.toolSchema(RequestUser.uid(), row.getName(), tool));
    }

    @Operation(summary = "工具试调用", description = "body: {args:{...}}；真实执行一次工具调用（审计照落）。"
            + "返回 {ok:true,resultText,durationMs} 或 {ok:false,error,durationMs}（业务失败不抛 5xx）；"
            + "每用户同时只允许一个试调用在跑")
    @Permission("mcp:write")
    @PostMapping("/servers/{id}/tools/{tool}/invoke")
    public ResultJson invokeTool(@PathVariable("id") String id, @PathVariable("tool") String tool,
                                 @RequestBody(required = false) Map<String, Object> body) {
        UserMcp row = visible(id);
        String uid = RequestUser.uid();
        Object raw = body == null ? null : body.get("args");
        if (raw != null && !(raw instanceof Map)) throw new BizException("入参必须是 JSON 对象");
        Map<String, Object> args = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> m) {
            m.forEach((k, v) -> args.put(String.valueOf(k), v));
        }
        if (invoking.putIfAbsent(uid, Boolean.TRUE) != null) {
            throw new BizException("上一个试调用还在执行，请稍候");
        }
        try {
            return ResultJson.ok(mcpClientService.invokeTool(uid, row.getName(), tool, args));
        } finally {
            invoking.remove(uid);
        }
    }

    @Operation(summary = "个人调用统计", description = "近 N 天（1..30，默认 7）本人的出站调用："
            + "总调用/成功/失败/平均耗时 + 按服务 + 按工具（Top 20）。只统计 channel=outbound 且 owner_uid=本人；"
            + "试调用同样计入；已删除服务的记录保留原服务名")
    @Permission("mcp:read")
    @GetMapping("/stats/self")
    public ResultJson selfStats(@RequestParam(value = "days", defaultValue = "7") Integer days) {
        int d = Math.max(1, Math.min(30, days == null ? 7 : days));
        String uid = RequestUser.uid();
        LocalDateTime since = LocalDateTime.now().minusDays(d);

        List<Map<String, Object>> sums = mcpCallLogMapper.selectMaps(new QueryWrapper<McpCallLog>()
                .select("COUNT(*) AS total", "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .eq("channel", "outbound").eq("owner_uid", uid).ge("created_at", since));
        Map<String, Object> sum = sums.isEmpty() ? Map.of() : sums.get(0);
        long total = num(sum.get("total"));
        long failed = num(sum.get("failedCnt"));
        long avgMs = num(sum.get("avgMs"));

        List<Map<String, Object>> byServerRaw = mcpCallLogMapper.selectMaps(new QueryWrapper<McpCallLog>()
                .select("credential_ref AS credRef", "COUNT(*) AS calls",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .eq("channel", "outbound").eq("owner_uid", uid).ge("created_at", since)
                .groupBy("credential_ref").orderByDesc("calls"));
        List<Map<String, Object>> byServer = new ArrayList<>();
        for (Map<String, Object> r : byServerRaw) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("server", serverOfCredentialRef(str(r.get("credRef"))));
            m.put("calls", num(r.get("calls")));
            m.put("failed", num(r.get("failedCnt")));
            m.put("avgMs", num(r.get("avgMs")));
            byServer.add(m);
        }

        List<Map<String, Object>> byToolRaw = mcpCallLogMapper.selectMaps(new QueryWrapper<McpCallLog>()
                .select("tool_name AS toolName", "COUNT(*) AS calls",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .eq("channel", "outbound").eq("owner_uid", uid).ge("created_at", since)
                .groupBy("tool_name").orderByDesc("calls").last("LIMIT 20"));
        List<Map<String, Object>> byTool = new ArrayList<>();
        for (Map<String, Object> r : byToolRaw) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tool", bareToolName(str(r.get("toolName"))));
            m.put("calls", num(r.get("calls")));
            m.put("failed", num(r.get("failedCnt")));
            m.put("avgMs", num(r.get("avgMs")));
            byTool.add(m);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total);
        data.put("success", total - failed);
        data.put("failed", failed);
        data.put("avgMs", avgMs);
        data.put("byServer", byServer);
        data.put("byTool", byTool);
        return ResultJson.ok(data);
    }

    // ==================== MCP 调用审计（仅管理员） ====================

    @Operation(summary = "MCP 调用审计-明细", description = "两个方向的全量记录：入站（外部客户端调 /ai/mcp/{token} 与 /ai/mcp）与出站（模型调用用户接入的外部工具）。字段：渠道/工具/凭据指代/归属/IP/耗时/结果。仅管理员；按时间倒序分页，支持渠道/工具/结果筛选")
    @Permission("mcp:read")
    @GetMapping("/audit/logs")
    public ResultJson auditLogs(@RequestParam(value = "channel", required = false) String channel,
                                @RequestParam(value = "tool", required = false) String tool,
                                @RequestParam(value = "success", required = false) Integer success,
                                @RequestParam(value = "page", defaultValue = "1") Integer page,
                                @RequestParam(value = "size", defaultValue = "20") Integer size,
                                HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        int p = Math.max(1, page == null ? 1 : page);
        int n = Math.min(100, Math.max(1, size == null ? 20 : size));
        LambdaQueryWrapper<McpCallLog> qw = new LambdaQueryWrapper<McpCallLog>()
                .orderByDesc(McpCallLog::getCreatedAt);
        if (channel != null && !channel.isBlank()) qw.eq(McpCallLog::getChannel, channel.trim());
        if (tool != null && !tool.isBlank()) qw.like(McpCallLog::getToolName, tool.trim());
        if (success != null) qw.eq(McpCallLog::getSuccess, success);
        long total = mcpCallLogMapper.selectCount(qw);
        // count 之后才拼 LIMIT：同一 wrapper 先数总数再取页（工作区无分页插件，手工 offset）
        qw.last("LIMIT " + (long) (p - 1) * n + ", " + n);
        List<McpCallLog> rows = mcpCallLogMapper.selectList(qw);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total);
        data.put("page", p);
        data.put("size", n);
        data.put("rows", rows);
        return ResultJson.ok(data);
    }

    @Operation(summary = "MCP 调用审计-汇总", description = "总调用/成功/失败/平均耗时 + 按工具×渠道分组统计（调用量倒序前 20；含出站渠道）。仅管理员")
    @Permission("mcp:read")
    @GetMapping("/audit/summary")
    public ResultJson auditSummary(HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", mcpCallLogMapper.selectCount(null));
        data.put("success", mcpCallLogMapper.selectCount(new LambdaQueryWrapper<McpCallLog>().eq(McpCallLog::getSuccess, 1)));
        data.put("failed", mcpCallLogMapper.selectCount(new LambdaQueryWrapper<McpCallLog>().eq(McpCallLog::getSuccess, 0)));
        // 按工具×渠道分组：同名工具在两类入口下语义不同（如 wenqu_ask 平台级/智能体端点）
        QueryWrapper<McpCallLog> gw = new QueryWrapper<McpCallLog>()
                .select("tool_name AS toolName", "channel", "COUNT(*) AS cnt",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .groupBy("tool_name", "channel")
                .orderByDesc("cnt")
                .last("LIMIT 20");
        data.put("byTool", mcpCallLogMapper.selectMaps(gw));
        return ResultJson.ok(data);
    }

    // ==================== 内部 ====================

    /** 出站凭据指代 mcp:{uid}/{服务名} → 服务名（服务名本身不允许含 /） */
    private static String serverOfCredentialRef(String ref) {
        if (ref == null || ref.isBlank()) return "";
        int slash = ref.lastIndexOf('/');
        return slash >= 0 && slash < ref.length() - 1 ? ref.substring(slash + 1) : ref;
    }

    /** Spring AI callback 名带短前缀（现为 w_q_，历史值 wen_qu_）：统计展示回裸名 */
    private static String bareToolName(String name) {
        if (name == null) return "";
        for (String p : new String[]{"w_q_", "wen_qu_"}) {
            if (name.startsWith(p)) return name.substring(p.length());
        }
        return name;
    }

    private static long num(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    /**
     * 审计是管理员视角（外部调用盘点）。注意 {@code /api/ai/mcp/**} 在 SecurityConfig 的
     * 登录放行名单里（个人 MCP 管理人人可用），且对带 API Key 的请求也放行——
     * 所以这里必须<b>方法内自查 admin</b>（fail-closed），不能依赖拦截器。
     */
    private void requireAdmin(HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "mcp:read")) {
            throw new BizException(403, "仅管理员可查看 MCP 调用审计");
        }
    }

    /**
     * 取本人可见的一条：不存在或非本人的个人行都按不存在处理（避免按 ID 遍历到别人的服务）；
     * 平台行对全员可见——它的工具要出现在每个人的 MCP 面板和智能体选择里。
     */
    private UserMcp visible(String id) {
        UserMcp row = adminService.findById(id);
        if (row == null) throw new BizException("MCP 服务不存在");
        if (UserMcp.SCOPE_PLATFORM.equals(row.getScope())) return row;
        if (!RequestUser.uid().equals(row.getUid())) throw new BizException("MCP 服务不存在");
        return row;
    }

    /** 写判据：个人行只由归属人写；平台行只由管理员级写（普通用户能看能用，不能改地址也不能停）。 */
    private UserMcp writable(String id, HttpServletRequest request) {
        UserMcp row = visible(id);
        if (UserMcp.SCOPE_PLATFORM.equals(row.getScope()) && !adminGuard.isAdmin(request)) {
            throw new BizException(403, "「" + row.getName() + "」是平台级 MCP 服务，仅管理员可维护");
        }
        return row;
    }

    /** 平台级服务不可删除：删掉后播种若不重建，全员失去该能力且界面无从恢复。要下线请停用。 */
    private UserMcp writableDeletable(String id, HttpServletRequest request) {
        UserMcp row = writable(id, request);
        if (UserMcp.SCOPE_PLATFORM.equals(row.getScope())) {
            throw new BizException("「" + row.getName() + "」是平台级 MCP 服务，不可删除；需要下线请停用");
        }
        return row;
    }

    private static String text(Map<?, ?> body, String key) {
        Object v = body.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }
}
