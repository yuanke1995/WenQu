package com.wenqu.ai.service;

import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.vo.mcp.McpInvokeVo;
import com.wenqu.ai.vo.mcp.McpProbeVo;
import com.wenqu.ai.vo.mcp.McpServerRowVo;
import com.wenqu.ai.vo.mcp.McpToolSchemaVo;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP（Model Context Protocol）客户端管理：把用户登记的 MCP Server 的工具动态接入 Function Calling
 * 链路（"工具生态层"——用户可自行添加外部工具，无需改代码）。
 * <p>
 * <b>归属：每人连自己的服务</b>。{@code c_ai_user_mcp} 按 uid 登记，连接池按 uid 分池——
 * 取工具时只拿自己那份，不会因为别人连了什么服务而影响自己。
 * <p>
 * 连接策略（容错优先，MCP 故障绝不影响问答主链路）：
 * - 连接在<b>后台线程</b>建立：状态接口/首次访问只负责对齐配置清单并立即返回，未连上的服务
 *   状态为 {@code connecting}，连完一个落一个状态（connected / failed:原因）；
 * - 单个 server 连接/初始化失败仅告警并跳过，不影响其他 server；失败后按退避序列在后台
 *   自动重试（{@link McpConnectionCore}），远端抖动类瞬时故障无需用户手动刷新；
 * - 问答链路取工具（{@link #toolCallbacks}）前会等待在途连接收敛——聊天拿到的工具集合
 *   与旧的同步行为一致，等待开销也收敛（initialize 最长 30s 必然返回）；
 * - 配置变化（增删改/启停）按<b>单服务增量</b>对齐：只断开/重连受影响的那个服务，其余健康连接、
 *   在途建连与失败退避都不受牵连——任一开关只动它自己；「全部重连」才整池重建；
 * - 某个用户长时间不用（{@link McpConnectionCore}）其连接池会被关闭回收，避免长连接无限堆积。
 * <p>
 * 工具暴露：每个成功连接的 server 的工具列表转 {@link SyncMcpToolCallback}（Spring AI ToolCallback），
 * 由问答侧的装配环节合并进请求；工具名自动带 server 前缀防冲突（Spring AI 默认行为）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class McpClientService {

    private final McpConnectionCore connectionCore;
    private final McpStatusReader statusReader;
    private final McpToolCallbackSupplier callbackSupplier;
    private final McpToolInvoker toolInvoker;
    private final McpResourceFacade resourceFacade;
    private final McpPoolPatrol poolPatrol;

    @PreDestroy
    public void shutdown() {
        connectionCore.shutdown();
    }

    /**
     * 返回某用户当前所有已启用 MCP 服务的工具（供问答侧装配环节合并）。
     * 内部先按该用户的配置对齐连接（懒加载 + 配置变更重连），连接失败的 server 工具自动跳过。
     *
     * @param uid 归属用户（只取这个人的服务）
     */
    public List<ToolCallback> toolCallbacks(String uid) {
        return toolCallbacks(uid, null);
    }

    /**
     * 同上，但只取指定 server 的工具（智能体级「具体项筛选」）。
     *
     * @param uid         归属用户
     * @param onlyServers null=不筛选（该用户全部已启用服务）；空集合=一个都不取；非空=只取这些（按服务名）
     */
    public List<ToolCallback> toolCallbacks(String uid, Set<String> onlyServers) {
        return toolCallbacks(uid, onlyServers, null);
    }

    /**
     * 同上，附带调用方智能体（出站审计用；工作流节点没有智能体维度，传 null）。
     * <p>审计包装必须放在这一层而不是 {@code McpToolProvider}：工作流节点直接调本方法取回调，
     * 走 provider 那层会漏掉工作流；而普通 delegate 又会破坏工作流按裸名找工具的判据，
     * 所以用 {@link SyncMcpToolCallback} 子类包装。
     */
    public List<ToolCallback> toolCallbacks(String uid, Set<String> onlyServers, String agentId) {
        return callbackSupplier.toolCallbacks(uid, onlyServers, agentId, false);
    }

    /**
     * 某用户的服务一览：每条服务的名称/地址/类型/启停/连接状态/可用工具。
     * 没登记服务时返回空列表（前端据此显示"还没有 MCP 服务"）。
     */
    public List<McpServerRowVo> serverStatuses(String uid, boolean verifyOnline) {
        return statusReader.serverStatuses(uid, verifyOnline);
    }

    public List<McpServerRowVo> serverStatuses(String uid, boolean verifyOnline, boolean withTools) {
        return statusReader.serverStatuses(uid, verifyOnline, withTools);
    }

    /**
     * 当前用户已登记并启用的服务名。
     * <p>用途：判定「智能体按名字指定的 MCP 服务」在该用户名下是否真的存在（名字是弱匹配，
     * 同名不同服务、或根本没登记都会让智能体的意图落空，需要显式告知而不是静默跳过）。
     * 复用已建立的连接（不额外建连）。
     */
    public Set<String> serverNames(String uid) {
        return statusReader.serverNames(uid);
    }

    /**
     * 定时健康巡检：把「远端挂掉却还显示已连接」的窗口收掉。
     */
    public void patrol() {
        poolPatrol.patrol();
    }

    /**
     * 对未连上的服务补一次重连（仅 enabled 且状态非 connected 的，健康连接一律不动）。
     */
    public void retryBroken(String uid) {
        connectionCore.retryBroken(uid);
    }

    /**
     * 配置变更（增删改/启停）后立刻对齐连接。按单服务增量：只连新增/被改动的服务、只断已删/
     * 已停用/地址变了的那一个，其余健康连接与在途建连原样保留——任一开关只影响它自己。
     * 立即返回，新建连在后台进行，最终状态由 /status 轮询看到。
     */
    public void refresh(String uid) {
        connectionCore.refresh(uid);
    }

    /**
     * 重连某个用户的<b>全部</b>服务（「全部重连」按钮）：整池拆掉按当前配置重建。
     * 立即返回——期间各服务状态为 connecting，由轮询看到最终结果。
     */
    public void reload(String uid) {
        connectionCore.reload(uid);
    }

    /**
     * 重连某个用户的<b>单个</b>服务（卡片上的「重连」按钮）：只断开并重连这一个，其余健康连接、
     * 在途建连与失败退避都不受牵连（与「任一开关只动它自己」同源）。已停用的服务不建连。
     * 立即返回——该服务状态由 connecting → connected/failed，由 /status 轮询看到。
     *
     * @param uid 归属用户（只动这个人的服务）
     * @param row 已校验归属与启停的服务记录（地址/类型/请求头拿最新配置建连）
     */
    public void reconnect(String uid, UserMcp row) {
        connectionCore.reconnect(uid, row);
    }

    /**
     * 临时连接测试（"添加服务"弹窗里用）：**不落配置、不进该用户的连接池**，连上取工具清单即关闭。
     * 用于"先测再存"，避免填错地址还得先保存再回来删。
     *
     * @param headersJson 本次显式填写的请求头（明文 JSON，已由 Controller 校验）；为空时若给了
     *                    {@code serverId} 则取该服务已保存的凭据——编辑态回显只有键名、拿不到明文，
     *                    不这样「测试连接」会对已存凭据的服务必然失败
     */
    public McpProbeVo probe(String url, String type, String headersJson, boolean headersExplicit,
                            String uid, String serverId) {
        return toolInvoker.probe(url, type, headersJson, headersExplicit, uid, serverId);
    }

    /**
     * 单个工具的入参 schema（管理页「试调用」右侧参数说明用）。
     */
    public McpToolSchemaVo toolSchema(String uid, String serverName, String toolName) {
        return toolInvoker.toolSchema(uid, serverName, toolName);
    }

    /**
     * 管理页「试调用」：真实执行一次工具调用。
     */
    public McpInvokeVo invokeTool(String uid, String serverName, String toolName,
                                  Map<String, Object> args) {
        return toolInvoker.invokeTool(uid, serverName, toolName, args);
    }

    /**
     * 浏览器能力内部直调：绕过「平台浏览器不进模型工具表」的过滤。
     * 仅供 {@link com.wenqu.ai.service.BrowserTools} 使用（云执行位置）。
     */
    public String callBrowserTool(String uid, String toolName, Map<String, Object> args) {
        return toolInvoker.callBrowserTool(uid, toolName, args);
    }

    /** 列出某用户已连接 server 的资源或资源模板（实现见 {@link McpResourceBrowser#list}）。 */
    public List<Map<String, Object>> listResources(String uid, Set<String> onlyServers, boolean templates) {
        return resourceFacade.listResources(uid, onlyServers, templates);
    }

    /** 读取一个具体资源（实现见 {@link McpResourceBrowser#read}；blob 只回前 64KB）。 */
    public List<Map<String, Object>> readResource(String uid, String server, String uri) {
        return resourceFacade.readResource(uid, server, uri);
    }
}
