package com.wenqu.ai.service.mcpapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.McpBatchRequest;
import com.wenqu.ai.dto.McpEnabledRequest;
import com.wenqu.ai.dto.McpImportRequest;
import com.wenqu.ai.dto.McpInvokeRequest;
import com.wenqu.ai.dto.McpProbeRequest;
import com.wenqu.ai.dto.McpServerAddRequest;
import com.wenqu.ai.dto.McpServerUpdateRequest;
import com.wenqu.ai.dto.McpToolLabelRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.mcp.McpClientService;
import com.wenqu.ai.service.mcp.McpProbeService;
import com.wenqu.ai.service.mcp.McpServerAdminService;
import com.wenqu.ai.service.mcp.McpToolLabelService;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.util.McpHeaders;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.mcp.McpImportVo;
import com.wenqu.ai.vo.mcp.McpInvokeVo;
import com.wenqu.ai.vo.mcp.McpProbeVo;
import com.wenqu.ai.vo.mcp.McpServerSavedVo;
import com.wenqu.ai.vo.mcp.McpStatusVo;
import com.wenqu.ai.vo.mcp.McpToolLabelVo;
import com.wenqu.ai.vo.mcp.McpToolSchemaVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** MCP 外部工具管理接口编排、权限判据与调用统计查询。 */
@Service
@RequiredArgsConstructor
public class McpWebService {

    private final McpClientService mcpClientService;
    private final McpToolLabelService labelService;
    private final ConfigService configService;
    private final AdminGuard adminGuard;
    private final ConfigCryptoService cryptoService;
    private final McpServerAdminService adminService;
    private final Map<String, Boolean> invoking = new ConcurrentHashMap<>();

    public ResultJson<McpStatusVo> status(Boolean retryBroken, Boolean verifyOnline, Boolean withTools) {
        String uid = RequestUser.uid();
        boolean toolsEnabled = configService.getBoolean("tool.enabled");
        if (Boolean.TRUE.equals(retryBroken)){ mcpClientService.retryBroken(uid); }
        return ResultJson.ok(new McpStatusVo(toolsEnabled,
                mcpClientService.serverStatuses(uid, Boolean.TRUE.equals(verifyOnline),
                        Boolean.TRUE.equals(withTools))));
    }

    public ResultJson<McpServerSavedVo> add(McpServerAddRequest req) {
        Map<String, Object> body = addMap(req);
        UserMcp row = adminService.add(text(body, "name"), text(body, "url"), text(body, "type"),
                body.get("enabled") == null ? null : Boolean.TRUE.equals(body.get("enabled")),
                body.get("headers"));
        return ResultJson.ok(new McpServerSavedVo(row.getId(), row.getName(), null));
    }

    public ResultJson<McpServerSavedVo> update(String id, McpServerUpdateRequest req, HttpServletRequest request) {
        UserMcp row = adminService.update(writable(id, request), req == null ? Map.of() : req.toMap());
        return ResultJson.ok(new McpServerSavedVo(row.getId(), row.getName(), null));
    }

    public ResultJson<McpServerSavedVo> setEnabled(String id, McpEnabledRequest req, HttpServletRequest request) {
        boolean enabled = req != null && Boolean.TRUE.equals(req.getEnabled());
        UserMcp row = adminService.setEnabled(writable(id, request), enabled);
        return ResultJson.ok(new McpServerSavedVo(row.getId(), null,
                Integer.valueOf(1).equals(row.getEnabled())));
    }

    public ResultJson<McpToolLabelVo> setToolLabel(String id, McpToolLabelRequest req, HttpServletRequest request) {
        UserMcp row = writable(id, request);
        String tool = req == null || req.getTool() == null ? null : String.valueOf(req.getTool());
        String label = req == null || req.getLabel() == null ? null : String.valueOf(req.getLabel());
        String stored = labelService.save(row, tool, label);
        String bare = tool.strip();
        return ResultJson.ok(new McpToolLabelVo(row.getId(), bare, stored == null ? bare : stored));
    }

    public ResultJson<McpServerSavedVo> delete(String id, HttpServletRequest request) {
        adminService.delete(writableDeletable(id, request));
        return ResultJson.ok(new McpServerSavedVo(id, null, null));
    }

    public ResultJson<BatchResultVo> batchDelete(McpBatchRequest req, HttpServletRequest request) {
        List<String> ids = BatchResults.parseIds(req == null ? Map.of() : batchMap(req));
        if (ids.isEmpty()){ return ResultJson.error("请先选择要删除的服务"); }
        return ResultJson.ok(adminService.batchDelete(ids, id -> writableDeletable(id, request)));
    }

    public ResultJson<BatchResultVo> batchEnabled(McpBatchRequest req, HttpServletRequest request) {
        Map<String, Object> body = req == null ? Map.of() : batchMap(req);
        List<String> ids = BatchResults.parseIds(body);
        boolean on = Boolean.TRUE.equals(body.get("enabled"));
        if (ids.isEmpty()){ return ResultJson.error("请先选择要操作的服务"); }
        return ResultJson.ok(adminService.batchEnabled(ids, on, id -> writable(id, request)));
    }

    public ResultJson<McpStatusVo> reload() {
        mcpClientService.reload(RequestUser.uid());
        return status(null, null, null);
    }

    public ResultJson<McpStatusVo> reconnect(String id) {
        UserMcp row = visible(id);
        mcpClientService.reconnect(RequestUser.uid(), row);
        return status(null, null, null);
    }

    public ResultJson<McpProbeVo> probe(McpProbeRequest req) {
        Map<String, Object> body = req == null ? Map.of() : req.toMap();
        boolean headersExplicit = body.containsKey("headers");
        String headersJson = headersExplicit ? McpHeaders.normalize(body.get("headers")) : null;
        String serverId = text(body, "serverId");
        if (Boolean.TRUE.equals(body.get("mergeHeaders")) && serverId != null && !serverId.isBlank()) {
            UserMcp row = visible(serverId);
            headersJson = McpHeaders.merge(cryptoService.decrypt(row.getHeaders()),
                    body.get("headers"), body.get("removedHeaderKeys"));
            headersExplicit = true;
        }
        return ResultJson.ok(mcpClientService.probe(new McpProbeService.ProbeArgs(
                text(body, "url"), text(body, "type"), headersJson,
                headersExplicit, RequestUser.uid(), serverId)));
    }

    public ResultJson<McpImportVo> importServers(McpImportRequest req) {
        Object raw = req == null ? null : req.getServers();
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new BizException("没有可导入的服务");
        }
        return ResultJson.ok(adminService.importServers(list));
    }

    public ResultJson<McpToolSchemaVo> toolSchema(String id, String tool) {
        UserMcp row = visible(id);
        return ResultJson.ok(mcpClientService.toolSchema(RequestUser.uid(), row.getName(), tool));
    }

    public ResultJson<McpInvokeVo> invokeTool(String id, String tool, McpInvokeRequest req) {
        UserMcp row = visible(id);
        String uid = RequestUser.uid();
        Object raw = req == null ? null : req.getArgs();
        if (raw != null && !(raw instanceof Map)){ throw new BizException("入参必须是 JSON 对象"); }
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

    private static Map<String, Object> addMap(McpServerAddRequest req) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (req == null){ return body; }
        body.put("name", req.getName());
        body.put("url", req.getUrl());
        body.put("type", req.getType());
        body.put("enabled", req.getEnabled());
        body.put("headers", req.getHeaders());
        return body;
    }

    private static Map<String, Object> batchMap(McpBatchRequest req) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ids", req.getIds());
        body.put("enabled", req.getEnabled());
        return body;
    }

    private UserMcp visible(String id) {
        UserMcp row = adminService.findById(id);
        if (row == null){ throw new BizException("MCP 服务不存在"); }
        if (UserMcp.SCOPE_PLATFORM.equals(row.getScope())){ return row; }
        if (!RequestUser.uid().equals(row.getUid())){ throw new BizException("MCP 服务不存在"); }
        return row;
    }

    private UserMcp writable(String id, HttpServletRequest request) {
        UserMcp row = visible(id);
        if (UserMcp.SCOPE_PLATFORM.equals(row.getScope()) && !adminGuard.isAdmin(request)) {
            throw new BizException(403, "「" + row.getName() + "」是平台级 MCP 服务，仅管理员可维护");
        }
        return row;
    }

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
}
