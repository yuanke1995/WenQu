package com.wenqu.ai.service.mcp;

import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.vo.mcp.McpServerRowVo;
import com.wenqu.ai.vo.mcp.McpToolVo;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.config.ConfigService;

/**
 * MCP 服务状态读取：在线校验、工具清单补齐与服务名枚举。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class McpStatusReader {

    private final McpConnectionCore core;
    private final ConfigService configService;
    private final McpToolLabelService labelService;
    private final ConfigCryptoService cryptoService;

    /**
     * 某用户的服务一览：每条服务的名称/地址/类型/启停/连接状态/可用工具。
     * 没登记服务时返回空列表（前端据此显示"还没有 MCP 服务"）。
     *
     * <p>两个读取档位：{@code verifyOnline=true} 对每个已连接服务同步发一次 listTools 在线校验
     * （远程 IO，单请求 1s~3.5s+、远端挂起要吃满 60s 请求超时）——MCP 管理页要"此刻真实状态"，
     * 值得付这个代价；{@code verifyOnline=false} 只读连接池里最近一次已知状态与配置清单
     * （纯本地内存）。只想拿服务清单的消费方（如智能体页填充「MCP 外部工具」下拉）一律走这档：
     * 若把在线校验无条件织进本接口，智能体页每次进入都会被远程 MCP 的延迟劫持：
     * Promise.all 会等它，转圈数秒起步。
     *
     * <p><b>第三档 {@code verifyOnline=false, withTools=true}</b>：只补工具清单、
     * <b>不翻转状态</b>。工作流画布的 mcp 节点要列该服务下的工具供用户选，纯本地档下 {@code tools}
     * 恒为空 ⇒ 工具下拉永远是空的（画布侧表现为「服务能选、工具选不出来」，节点必然停在必填校验上）；
     * 而让它走 {@code verifyOnline=true} 又会把打开节点抽屉的代价变成同步远程 IO。
     * 这一档取两者中间：对已连接服务发 listTools 拿工具名，但拿到失败也只当
     * 「本轮没取到工具」——状态显示维持粘性 connected，语义仍由 MCP 管理页的在线校验负责。
     *
     * @param uid          归属用户
     * @param verifyOnline true=对已连接服务做在线校验（可把"假绿"翻成失败）；false=只报最近已知状态
     * @param withTools    true=额外对已连接服务取一次工具清单（只补 tools，不改状态）
     */
    public List<McpServerRowVo> serverStatuses(String uid, boolean verifyOnline) {
        return serverStatuses(uid, verifyOnline, false);
    }

    List<McpServerRowVo> serverStatuses(String uid, boolean verifyOnline, boolean withTools) {
        if (uid == null || uid.isBlank()) {
            return List.of();
        }
        McpUserPool pool = core.ensureConnections(uid);

        // 锁内只做本地快照（清单/状态/客户端引用），立即放锁。在线校验的 listTools 是秒级远程
        // IO（远端挂起要吃满 60s 请求超时），持锁会把智能体页等只读消费方堵在同一把池锁上
        // ——智能体列表被 MCP 拖住转圈的根因。临界区纪律见 {@link McpUserPool}。
        List<UserMcp> rowsSnap;
        Map<String, String> statesSnap;
        Map<String, McpSyncClient> clientsSnap;
        synchronized (pool) {
            rowsSnap = new ArrayList<>(pool.rows);
            statesSnap = new LinkedHashMap<>(pool.states);
            clientsSnap = new LinkedHashMap<>(pool.clients);
        }

        // "connected" 是粘性状态：连接成功那一刻写入后再也不会自动失效，远端进程被关停、
        // 网络中断都发现不了，状态会一直显示"已连接"（绿点）。verifyOnline 档对缓存客户端发
        // 一次 listTools 当作在线校验：失败就把状态翻成 failed（而不是被 catch 吞掉继续显示
        // 绿色），成功则保持 connected（若上轮因瞬时错误被误标 failed，这一刻也会自动恢复）。
        // 改配置/空闲回收重建连接时另走 ensureConnections 重连。
        Map<String, List<McpToolVo>> toolsOk = new LinkedHashMap<>();
        Map<String, String> flip = new LinkedHashMap<>();
        for (UserMcp row : rowsSnap) {
            if (!Integer.valueOf(1).equals(row.getEnabled())) {
                continue;
            }
            if (!"connected".equals(statesSnap.get(row.getName()))) {
                continue;
            }
            boolean online = verifyOnline;
            // withTools 档：与在线校验同一段远程 IO，但不把失败翻成 failed（见方法注释第三档）
            if (!online && !withTools) {
                continue;
            }
            validateServer(new ValidationScope(uid, row.getName(), clientsSnap.get(row.getName()), online,
                    pool, toolsOk, flip));
        }
        if (verifyOnline) {
            applyFlips(pool, clientsSnap, flip);
        }
        return buildRows(rowsSnap, statesSnap, toolsOk, flip);
    }

    private void validateServer(ValidationScope scope) {
        String uid = scope.uid();
        String serverName = scope.serverName();
        McpSyncClient c = scope.client();
        boolean online = scope.online();
        if (c == null) {
            if (online) {
                scope.flip().put(serverName, "failed:连接已失效");
            }
            return;
        }
        try {
            List<McpSchema.Tool> fresh = c.listTools().tools();
            // 管理页/画布这一档本来就是实时远程，顺手回填缓存（下一次问答不用再等）
            core.putCacheIfCurrent(scope.pool(), serverName, c, fresh);
            scope.toolsOk().put(serverName, McpServerViews.toolRows(fresh,
                    (ignored, toolName) -> labelService.label(uid, toolName)));
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "连接已断开" : e.getMessage();
            if (online) {
                scope.flip().put(serverName, "failed:" + msg);
                log.info("[MCP] uid={} server {} 在线校验未通过，状态翻为断开: {}", uid, serverName, msg);
            } else {
                // 只补工具这一档：取不到就当「本轮没取到」，状态维持粘性 connected 不翻转
                log.info("[MCP] uid={} server {} 工具清单获取失败（本轮不取，状态维持原样）: {}",
                        uid, serverName, msg);
            }
        }
    }

    /** 单个服务的在线校验上下文。 */
    private record ValidationScope(String uid, String serverName, McpSyncClient client, boolean online,
                                   McpUserPool pool, Map<String, List<McpToolVo>> toolsOk,
                                   Map<String, String> flip) {
    }

    private void applyFlips(McpUserPool pool, Map<String, McpSyncClient> clientsSnap,
                            Map<String, String> flip) {
        // 翻转回写锁内做，且仅当池里仍是刚才校验的那个连接（期间配置重建/重连换了新 client
        // 就不覆盖——新连接的状态归新一轮流程管）
        if (flip.isEmpty()) {
            return;
        }
        synchronized (pool) {
            flip.forEach((name, st) -> {
                if (pool.clients.get(name) == clientsSnap.get(name)) {
                    pool.states.put(name, st);
                }
            });
        }
    }

    private List<McpServerRowVo> buildRows(List<UserMcp> rowsSnap, Map<String, String> statesSnap,
                                           Map<String, List<McpToolVo>> toolsOk, Map<String, String> flip) {
        List<McpServerRowVo> out = new ArrayList<>();
        for (UserMcp row : rowsSnap) {
            List<McpToolVo> tools = toolsOk.getOrDefault(row.getName(), List.of());
            out.add(McpServerViews.row(row,
                    McpServerViews.displayState(row, statesSnap.get(row.getName()), flip.get(row.getName())),
                    tools, cryptoService.decrypt(row.getHeaders())));
        }
        return out;
    }

    /**
     * 当前用户已登记并启用的服务名。
     * <p>用途：判定「智能体按名字指定的 MCP 服务」在该用户名下是否真的存在（名字是弱匹配，
     * 同名不同服务、或根本没登记都会让智能体的意图落空，需要显式告知而不是静默跳过）。
     * 复用已建立的连接（不额外建连）。
     */
    public Set<String> serverNames(String uid) {
        if (uid == null || uid.isBlank()) {
            return Set.of();
        }
        McpUserPool pool = core.ensureConnections(uid);
        List<UserMcp> rows;
        synchronized (pool) {
            rows = new ArrayList<>(pool.rows);
        }
        return McpServerViews.enabledNames(rows);
    }
}
