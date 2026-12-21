package com.wenqu.ai.service.mcp;

import com.wenqu.ai.model.UserMcp;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;

/**
 * 单个用户的 MCP 连接池：连接、状态与本次对齐的配置快照。
 * <p>
 * 临界区纪律：{@code synchronized (pool)} 只保护内存结构（clients/states/rows）的读写；
 * 一切远程 IO（initialize / listTools / closeGracefully）都在锁外做——否则持锁等网络
 * （远端挂起时 listTools 60s、重连握手 30s/服务）会把 /status、问答取工具这些只读消费方
 * 一起堵在锁上（智能体列表被 MCP 页在线校验/刷新拖住转圈的根因）。锁外操作的回写必须
 * 比对该服务的建连代次（{@code tokens}）或 client 引用，防止过期结果覆盖新一轮的状态。
 */
final class McpUserPool {

    /** 工具清单缓存 TTL：问答/工作流每轮都要工具表，而每次 {@code listTools()} 都是远程往返。 */
    static final long TOOLS_CACHE_TTL_MILLIS = 5 * 60_000L;

    /**
     * 摘除池内全部连接并清空状态/清单，返回摘下的连接。调用方拿去在<b>锁外</b>关：
     * closeGracefully 对 streamable 会发 DELETE 关会话，是远程 IO，不进临界区——
     * 否则持有池锁等网络，/status 等读者全被堵住。
     */
    List<McpSyncClient> detachAll() {
        List<McpSyncClient> stale = new ArrayList<>(clients.values());
        clients.clear();
        states.clear();
        specs.clear();
        toolsCache.clear();
        toolsRefreshing.clear();
        rows = List.of();
        fingerprint = "";
        // 作废全部在途任务：整池重建后旧任务的连接不能再回写
        tokens.replaceAll((name, token) -> token + 1);
        return stale;
    }

    /** 摘掉某服务的连接并清其目标配置（调用方持池锁）；返回的 client 由调用方锁外关闭 */
    List<McpSyncClient> detachServer(String name) {
        McpSyncClient c = clients.remove(name);
        specs.remove(name);
        toolsCache.remove(name);
        toolsRefreshing.remove(name);
        bumpToken(name); // 作废该服务的在途建连任务
        return c == null ? List.of() : List.of(c);
    }

    /** 该服务的建连代次 +1（持有池锁时调用） */
    int bumpToken(String name) {
        return tokens.merge(name, 1, Integer::sum);
    }

    /** 在途任务是否仍代表该服务的当前意图（持有池锁时调用） */
    boolean tokenCurrent(String name, int token) {
        return Integer.valueOf(token).equals(tokens.get(name));
    }

    /** 本次对齐的配置指纹（变化才做增量对齐） */
    String fingerprint = "";
    /** name → 建连代次：该服务每次被重新调度（启停/改配置/删除/整池重建）时 +1，旧任务回写前比对 */
    final Map<String, Integer> tokens = new LinkedHashMap<>();
    /** name → 当前连接/在途任务对应的配置（地址+类型+请求头摘要）；与实际不符即需断开重连 */
    final Map<String, String> specs = new LinkedHashMap<>();
    /** 在途的后台连接任务（取工具前逐个 join；完成即被清理） */
    final List<Future<?>> tasks = new ArrayList<>();
    /** 最近一次被使用的时间（闲置回收用） */
    long lastAccess = System.currentTimeMillis();
    /** name → 已连接客户端 */
    final Map<String, McpSyncClient> clients = new LinkedHashMap<>();
    /** name → 连接状态（connected / failed:原因 / disabled） */
    final Map<String, String> states = new LinkedHashMap<>();
    /** name → 工具清单缓存（连接成功时预热；TTL 内问答/工作流不再远程 listTools） */
    final Map<String, CachedTools> toolsCache = new LinkedHashMap<>();
    /** name → 是否有过期清单的后台刷新在跑（单飞：TTL 到期只发一次远程） */
    final Set<String> toolsRefreshing = new LinkedHashSet<>();
    /** 本次对齐的服务清单（状态展示按此顺序） */
    List<UserMcp> rows = new ArrayList<>();

    /** 一份工具清单缓存：工具对象不可变，缓存本身只记拉取时刻 */
    record CachedTools(List<McpSchema.Tool> tools, long fetchedAt) {
        boolean fresh(long now) {
            return now - fetchedAt < TOOLS_CACHE_TTL_MILLIS;
        }
    }

    /** 一次建连任务：目标服务 + 调度时的建连代次（回写前校验，过期即丢弃） */
    record ConnectTarget(UserMcp row, int token) {
    }
}
