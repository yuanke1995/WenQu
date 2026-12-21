package com.wenqu.ai.service.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.agents.BrowserTools;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;

/**
 * MCP 资源面（resources / resource templates）的读取与归一化（从 {@link McpClientService} 抽出）。
 *
 * <p>资源面与工具面并列，容错口径必须一致：连接失败或 server 未实现 resources 能力的只跳过
 * 并记一行，不影响其它 server。这里只做「取到 → 归一化成 Map」，连接池的建连/对齐/代次
 * 仍归 {@link McpClientService}，由 {@code poolLookup} 回调注入。
 *
 * <p>拆出来的理由：资源面的协议字段与截断口径（blob 只回前 64KB）独立于连接生命周期管理，
 * 混在池管理类里时，改协议字段要读完整套连接调度才敢下手。
 */
@Slf4j
@Component
public class McpResourceBrowser {

    /** blob 回传给模型的上限：编码后 64KB，避免大二进制塞满上下文。 */
    private static final int BLOB_RETURN_LIMIT = 65536;

    /**
     * 列出某用户已连接 server 的资源或资源模板。
     *
     * @param templates true=listResourceTemplates，false=listResources
     */
    public List<Map<String, Object>> list(String uid, Set<String> onlyServers, boolean templates,
                                          Map<String, McpSyncClient> clients) {
        if (uid == null || uid.isBlank()){ return List.of(); }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, McpSyncClient> e : clients.entrySet()) {
            String server = e.getKey();
            if (onlyServers != null && !onlyServers.contains(server)){ continue; }
            if (BrowserTools.PLATFORM_BROWSER_SERVER.equals(server)){ continue; }
            try {
                collect(server, e.getValue(), templates, out);
            } catch (Exception ex) {
                log.info("[MCP] server {} 不支持或读取 {} 失败（跳过）: {}", server,
                        templates ? "resourceTemplates" : "resources", ex.getMessage());
            }
        }
        return out;
    }

    private void collect(String server, McpSyncClient client, boolean templates,
                         List<Map<String, Object>> out) {
        if (templates) {
            McpSchema.ListResourceTemplatesResult r = client.listResourceTemplates();
            if (r == null || r.resourceTemplates() == null){ return; }
            for (McpSchema.ResourceTemplate t : r.resourceTemplates()){ out.add(templateRow(server, t)); }
            return;
        }
        McpSchema.ListResourcesResult r = client.listResources();
        if (r == null || r.resources() == null){ return; }
        for (McpSchema.Resource res : r.resources()){ out.add(resourceRow(server, res)); }
    }

    /**
     * 读取一个具体资源。返回 {@code {server,uri,mimeType,text,blobBase64}} 列表项；
     * blob 只回编码后的前 64KB。
     *
     * @param clientLookup 按 server 名取已连接客户端（null=未连接）
     */
    public List<Map<String, Object>> read(String uid, String server, String uri,
                                          Supplier<McpSyncClient> clientLookup) {
        if (uid == null || uid.isBlank()){ throw new BizException("需要用户上下文"); }
        if (server == null || server.isBlank()){ throw new BizException("缺少 server 名"); }
        if (uri == null || uri.isBlank()){ throw new BizException("缺少资源 uri"); }
        McpSyncClient client = clientLookup.get();
        if (client == null){ throw new BizException("MCP 服务未连接或不存在：" + server); }
        McpSchema.ReadResourceResult res = client.readResource(new McpSchema.ReadResourceRequest(uri));
        List<Map<String, Object>> out = new ArrayList<>();
        if (res == null || res.contents() == null){ return out; }
        for (McpSchema.ResourceContents c : res.contents()) {
            out.add(contentRow(server, c));
        }
        return out;
    }

    /** 单条资源内容的归一化（文本原样；二进制截断并标记 truncated）。 */
    private static Map<String, Object> contentRow(String server, McpSchema.ResourceContents c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("server", server);
        m.put("uri", c.uri());
        m.put("mimeType", c.mimeType());
        if (c instanceof McpSchema.TextResourceContents t) {
            m.put("text", t.text());
        } else if (c instanceof McpSchema.BlobResourceContents b) {
            String blob = b.blob() == null ? "" : b.blob();
            m.put("blobBase64", blob.length() > BLOB_RETURN_LIMIT ? blob.substring(0, BLOB_RETURN_LIMIT) : blob);
            m.put("truncated", blob.length() > BLOB_RETURN_LIMIT);
        }
        return m;
    }

    /** 一条资源的归一化展示（server 归属 + 协议字段）。 */
    private static Map<String, Object> resourceRow(String server, McpSchema.Resource r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("server", server);
        m.put("uri", r.uri());
        m.put("name", r.name());
        m.put("title", r.title());
        m.put("description", r.description());
        m.put("mimeType", r.mimeType());
        m.put("size", r.size());
        return m;
    }

    private static Map<String, Object> templateRow(String server, McpSchema.ResourceTemplate t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("server", server);
        m.put("uriTemplate", t.uriTemplate());
        m.put("name", t.name());
        m.put("title", t.title());
        m.put("description", t.description());
        m.put("mimeType", t.mimeType());
        return m;
    }
}
