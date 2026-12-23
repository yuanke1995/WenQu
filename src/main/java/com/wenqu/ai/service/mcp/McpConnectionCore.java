package com.wenqu.ai.service.mcp;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.thread.ManagedPools;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * MCP 连接池管理：配置对齐、后台建连、失败退避重试与空闲回收。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class McpConnectionCore {

    /** 每个用户最多接入的 server 数（防误配超长列表拖垮问答） */
    private static final int MAX_SERVERS = 10;
    /**
     * 空闲连接池回收阈值：该用户的连接超过这个时长没被用过就关掉（SSE/streamable 是长连接，
     * 不能无限挂着）。30min 偏激进——隔半小时回来看一眼 MCP 页就触发整池重建，每个服务重新
     * 握手（远端抖动时还连不上），体感就是"每次点开都要去连接"。出站长连接量小
     * （≤{@link #MAX_SERVERS} 条/用户），放宽到 6h：工作日内基本不重建，过夜后首次访问重建一次。
     */
    private static final long IDLE_EVICT_MILLIS = 6 * 60 * 60_000L;
    /**
     * 连接失败的后台重试退避序列（秒）。远端"间歇性掐握手"（Remote host terminated the
     * handshake）类瞬时故障多数在一两轮内恢复；全部用尽后停在 failed，等用户点「刷新」或
     * 重新启用/改配置（该服务重新对齐）。只在后台跑，绝不占 HTTP 请求线程。
     */
    private static final long[] RETRY_DELAYS_SECONDS = {30, 60, 120, 300, 600};

    private final UserMcpMapper userMcpMapper;
    private final McpConnectionSupport support;
    private final McpConnectionWaiter waiter;
    private final TaskEventHub eventHub;

    /** 连接池按用户隔离：uid → 该用户的连接与状态 */
    private final Map<String, McpUserPool> pools = new ConcurrentHashMap<>();

    /**
     * 后台连接线程池：连接/握手是慢 IO（单 server initialize 最长 30s），绝不能占着 HTTP
     * 请求线程等。cached 池按需起线程，
     * 任务数以「正在重建连接的用户数」为上界，不会失控。
     */
    private final ExecutorService connectExecutor = ManagedPools.cached("mcp-connect", true);

    /** 失败重试调度：单线程串行足够——重试是低频后台行为，串行天然温和（不 burst 远端） */
    private final ScheduledExecutorService retryScheduler = ManagedPools.singleScheduled("mcp-retry", true);

    void shutdown() {
        connectExecutor.shutdownNow();
        retryScheduler.shutdownNow();
        List<McpSyncClient> stale = new ArrayList<>();
        pools.values().forEach(p -> {
            synchronized (p) {
                stale.addAll(p.detachAll());
            }
        });
        McpCodecs.closeQuietly(stale);
    }

    Map<String, McpUserPool> pools() {
        return pools;
    }

    void awaitConnect(McpUserPool pool, long waitMs) {
        waiter.awaitConnect(pool, waitMs);
    }

    /**
     * 按该用户当前配置对齐连接（懒加载；配置指纹变化才做增量对齐）。<b>只对齐清单、立即返回</b>：
     * 具体连接丢给后台线程（{@link #connectAsync}），调用方拿到池时未连上的服务状态是
     * {@code connecting}。这样 /status 之类只需清单的调用不再被 30s 级的握手拖住；
     * 需要工具的调用方（问答链路）再显式
     * {@link #awaitConnect} 等收敛。返回的一定是 {@link #pools} 里的活池：先对齐自己的池
     * （顺带刷新 lastAccess），再做全局空闲回收——顺序反了的话，回收会把自己刚取出的闲置池
     * 关掉并从 map 摘除，调用方随后按 uid 再 get 就拿不到，对着已出 map 的"僵尸池"继续用。
     */
    McpUserPool ensureConnections(String uid) {
        McpUserPool pool = pools.computeIfAbsent(uid, k -> new McpUserPool());
        List<McpSyncClient> stale = List.of();
        synchronized (pool) {
            pool.lastAccess = System.currentTimeMillis();
            List<UserMcp> rows = userMcpMapper.selectList(new LambdaQueryWrapper<UserMcp>()
                    .eq(UserMcp::getUid, uid).orderByAsc(UserMcp::getCreateTime));
            if (rows.size() > MAX_SERVERS) {
                rows = rows.subList(0, MAX_SERVERS);
                log.warn("[MCP] uid={} 登记的 server 超过上限 {}，其余忽略", uid, MAX_SERVERS);
            }
            rows = withPlatformServers(rows);
            String fingerprint = support.fingerprintOf(rows);
            if (fingerprint.equals(pool.fingerprint)) {
                return pool; // 配置未变，沿用现有连接（空闲回收统一在锁外做，见方法尾）
            }
            // 配置变了：按单服务比对，只动受影响的那个（健康连接、在途建连、失败退避都不牵连）
            List<McpUserPool.ConnectTarget> toConnect = new ArrayList<>();
            stale = reconcile(pool, rows, toConnect);
            pool.fingerprint = fingerprint;
            pool.rows = new ArrayList<>(rows);
            if (!toConnect.isEmpty()) {
                final String fuid = uid;
                final McpUserPool p = pool;
                final List<McpUserPool.ConnectTarget> targets = List.copyOf(toConnect);
                pool.tasks.removeIf(Future::isDone);
                pool.tasks.add(connectExecutor.submit(() -> connectAsync(fuid, p, targets)));
            }
        }
        // 旧连接的 closeGracefully 是远程 IO（streamable 会发 DELETE 关会话），锁外关闭——
        // 放在临界区里会把池锁握在手里等网络
        McpCodecs.closeQuietly(stale);
        // 空闲回收也不再持本池锁调用（它要拿别的池的锁）：锁内嵌套他池锁既拖长临界区又有
        // 理论上的锁序死锁面；两个分支现在统一在锁外做这一步
        evictIdlePools();
        return pool;
    }

    /**
     * 并上平台级服务（{@code scope=platform}）。
     * <p>平台能力的 MCP（如浏览器操作）不是个人资产：要求每人先去面板登记一次地址，
     * 智能体按名字指定它时就会对没登记的人落空。全员挂载这一行，写路径由接口层收给管理员。
     * <p>同名时个人行优先——用户自己填了同名服务，说明他要连自己那一个（例如自建实例带登录态），
     * 平台行让位。平台行不占 {@code MAX_SERVERS}：那个上限管的是「个人能加多少个」，
     * 一个都没加的人照样要有平台能力。
     */
    private List<UserMcp> withPlatformServers(List<UserMcp> personal) {
        List<UserMcp> platform = userMcpMapper.selectList(new LambdaQueryWrapper<UserMcp>()
                .eq(UserMcp::getScope, UserMcp.SCOPE_PLATFORM).orderByAsc(UserMcp::getCreateTime));
        if (platform.isEmpty()) {
            return personal;
        }
        Set<String> taken = new HashSet<>();
        for (UserMcp r : personal) {
            taken.add(r.getName());
        }
        List<UserMcp> out = new ArrayList<>(personal);
        for (UserMcp r : platform) {
            if (!taken.add(r.getName())) {
                continue;
            }
            out.add(r);
        }
        return out;
    }

    /**
     * 把池内连接对齐到最新配置，返回需要锁外关闭的旧连接（调用方持池锁）。
     * <p>
     * 逐服务判定：已删除/已停用/地址或类型变了 → 摘连接；新增/重新启用/配置变了 → 排进待连清单；
     * 配置没变的健康连接与在途任务原样保留。这就是「任一开关只动它自己」的落点——
     * 每次变化都整池重建时，任何一个服务的启停都会把所有服务断开重握手（坏服务还要再失败一轮）。
     */
    private List<McpSyncClient> reconcile(McpUserPool pool, List<UserMcp> rows,
                                          List<McpUserPool.ConnectTarget> toConnect) {
        List<McpSyncClient> stale = new ArrayList<>();
        Set<String> alive = new LinkedHashSet<>();
        for (UserMcp row : rows) {
            String name = row.getName();
            if (name == null || name.isBlank() || row.getUrl() == null || row.getUrl().isBlank()) {
                continue;
            }
            alive.add(name);
            String spec = McpCodecs.specOf(row);
            if (!Integer.valueOf(1).equals(row.getEnabled())) {
                stale.addAll(pool.detachServer(name));
                pool.states.put(name, "disabled"); // 停用的服务直接跳过连接
                continue;
            }
            if (pool.clients.containsKey(name) && spec.equals(pool.specs.get(name))) {
                // 失败态不在这一步「复活」：在线校验判死的连接还挂在池里，改别的服务不能把它刷回绿点
                String st = pool.states.get(name);
                if (st == null || !st.startsWith("failed")) {
                    pool.states.put(name, "connected");
                }
                continue;
            }
            if ("connecting".equals(pool.states.get(name)) && spec.equals(pool.specs.get(name))) {
                continue; // 同一配置已有在途任务，别重复建连（会互踩+泄漏连接）
            }
            stale.addAll(pool.detachServer(name)); // 旧配置的连接与在途任务一并作废
            pool.states.put(name, "connecting");
            pool.specs.put(name, spec);
            toConnect.add(new McpUserPool.ConnectTarget(row, pool.bumpToken(name)));
        }
        // 清单里已不存在的服务：摘连接、作废在途任务、清状态
        Set<String> known = new LinkedHashSet<>(pool.states.keySet());
        known.addAll(pool.clients.keySet());
        known.addAll(pool.specs.keySet());
        for (String name : known) {
            if (alive.contains(name)) {
                continue;
            }
            stale.addAll(pool.detachServer(name));
            pool.states.remove(name);
        }
        pool.states.keySet().retainAll(alive);
        pool.specs.keySet().retainAll(alive);
        pool.tokens.keySet().retainAll(alive);
        return stale;
    }

    /**
     * 后台逐个建连（单用户内串行，与旧的同步行为一致）。每个 server 连完立刻在锁内落状态，
     * 让轮询中的 /status 尽快看到。回写前校验该服务的建连代次：期间它被停用/删除/改配置
     * （代次已前进）就丢弃结果并关掉刚建好的连接——新的对齐流程会按新配置重连。
     */
    private void connectAsync(String uid, McpUserPool pool, List<McpUserPool.ConnectTarget> targets) {
        for (McpUserPool.ConnectTarget target : targets) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            connectOne(uid, pool, target, 0);
            publish(uid);
        }
    }

    /**
     * 连接单个服务并回写状态（connectAsync 与失败重试共用）。
     * <p>
     * 状态回写紧跟 initialize 成功、在锁内完成；工具数日志的 listTools 单独兜 try 且绝不影响
     * 状态——listTools 必须单独兜 try：若它被远端掐断而未兜住，
     * 异常会直接炸掉整个建连任务：该服务永远停在 connecting、
     * 排在后面的服务再也不连、也没人重试，
     * 用户看到的就是"每次点开都在连接中"。
     *
     * @param attempt 已用掉的重试次数（0=首次连接）；失败后按它推进退避序列
     */
    private void connectOne(String uid, McpUserPool pool, McpUserPool.ConnectTarget target, int attempt) {
        UserMcp row = target.row();
        String name = row.getName();
        String type = row.getType() == null || row.getType().isBlank() ? "streamable" : row.getType();
        McpSyncClient client = null;
        try {
            client = support.connect(name, row.getUrl(), type, support.headersOf(row));
            client.initialize();
        } catch (Exception e) {
            if (client != null) {
                try {
                    client.closeGracefully();
                } catch (Exception ignore) {
                    // 半初始化的连接，关闭失败无需处理
                }
            }
            synchronized (pool) {
                if (!pool.tokenCurrent(name, target.token())) {
                    return;// 该服务已停用/删除/改配置，本轮作废
                }
                pool.states.put(name, "failed:" + McpCodecs.rootMessage(e));
            }
            log.warn("[MCP] uid={} server {} ({}) 连接失败（跳过，不影响问答）: {}",
                    uid, name, type, McpCodecs.rootMessage(e));
            scheduleRetry(uid, pool, target, attempt + 1);
            return;
        }
        boolean keep;
        synchronized (pool) {
            keep = pool.tokenCurrent(name, target.token());
            if (keep) {
                pool.clients.put(name, client);
                pool.specs.put(name, McpCodecs.specOf(row));
                pool.states.put(name, "connected");
            }
        }
        if (!keep) {
            McpCodecs.closeQuietly(List.of(client)); // 过期任务：关掉刚建的连接直接收工（锁外关，远程 IO）
            return;
        }
        int toolCount = -1;
        try {
            List<McpSchema.Tool> tools = client.listTools().tools();
            toolCount = tools.size();
            // 同一次结果直接预热工具缓存：连接后的第一轮问答不必再付一次远程 listTools
            putCacheIfCurrent(pool, name, client, tools);
        } catch (Exception e) {
            // 仅影响日志的工具数展示；连接已建立、状态已落。远端若真死了，/status 的
            // 在线校验或下一次取工具会把状态翻成 failed
        }
        log.info("[MCP] uid={} server {} ({}) 连接成功，工具 {}",
                uid, name, type, toolCount < 0 ? "数未知（列表拉取失败）" : toolCount + " 个");
    }

    /**
     * 连接失败后的后台退避重试：按 {@link #RETRY_DELAYS_SECONDS} 逐轮加间隔，全部用尽停在
     * failed。执行前校验该服务的建连代次与服务状态——只重试仍停在 failed 的服务：被停用/删除/
     * 改配置（代次前进）或手动「刷新」（置 connecting）已接管的不碰，避免互踩建连。
     */
    void scheduleRetry(String uid, McpUserPool pool, McpUserPool.ConnectTarget target, int attempt) {
        if (attempt > RETRY_DELAYS_SECONDS.length) {
            return;
        }
        long delay = RETRY_DELAYS_SECONDS[attempt - 1];
        String name = target.row().getName();
        try {
            retryScheduler.schedule(() -> {
                synchronized (pool) {
                    if (!pool.tokenCurrent(name, target.token())) {
                        return;
                    }
                    String st = pool.states.get(name);
                    if (st == null || !st.startsWith("failed")) {
                        return;
                    }
                    pool.states.put(name, "connecting");
                }
                log.info("[MCP] uid={} server {} 第 {} 次后台重试", uid, name, attempt);
                connectOne(uid, pool, target, attempt);
                publish(uid);
            }, delay, TimeUnit.SECONDS);
        } catch (Exception e) {
            // 调度器已 shutdown（应用关闭中）等情况：保持 failed 即可，不影响主流程
        }
    }

    /** 写入工具缓存：连接已换代（快照时的 client 不在池里了）就丢弃，避免旧连接的清单盖到新连接上 */
    void putCacheIfCurrent(McpUserPool pool, String name, McpSyncClient client, List<McpSchema.Tool> tools) {
        synchronized (pool) {
            if (pool.clients.get(name) != client) {
                return;
            }
            pool.toolsCache.put(name, new McpUserPool.CachedTools(List.copyOf(tools), System.currentTimeMillis()));
        }
    }

    /** 过期清单的后台刷新（每服务单飞）：失败继续用旧清单，下一轮再试 */
    void refreshToolsAsync(McpUserPool pool, String uid, String name, McpSyncClient client) {
        synchronized (pool) {
            if (!pool.toolsRefreshing.add(name)) {
                return;// 已有刷新在跑，别堆任务
            }
        }
        try {
            connectExecutor.submit(() -> {
                try {
                    List<McpSchema.Tool> tools = client.listTools().tools();
                    putCacheIfCurrent(pool, name, client, tools);
                    log.debug("[MCP] uid={} server {} 工具清单后台刷新完成（{} 个）", uid, name, tools.size());
                } catch (Exception e) {
                    log.debug("[MCP] uid={} server {} 工具清单后台刷新失败（继续用旧清单）: {}",
                            uid, name, e.getMessage());
                } finally {
                    synchronized (pool) {
                        pool.toolsRefreshing.remove(name);
                    }
                }
            });
        } catch (Exception e) {
            // 调度器已 shutdown（应用关闭中）：清掉标记，不影响本轮
            synchronized (pool) {
                pool.toolsRefreshing.remove(name);
            }
        }
    }

    public void retryBroken(String uid) {
        if (uid == null || uid.isBlank()) {
            return;
        }
        McpUserPool pool = ensureConnections(uid);

        // 锁内只做三件事：挑出要重连的目标、摘掉旧连接、置 connecting。connect+initialize 是
        // 秒级远程 IO（单服务最长 30s），持锁做会把 /status 等只读消费方堵在池锁上。
        // 临界区纪律见 {@link McpUserPool}。
        List<McpSyncClient> stale = new ArrayList<>();
        List<McpUserPool.ConnectTarget> targets = prepareRetryTargets(pool, stale);
        McpCodecs.closeQuietly(stale); // 旧连接的 closeGracefully 是远程 IO，锁外关闭

        // 锁外逐个重连（与后台 connectAsync 同为慢 IO；只碰坏连接，代价与失败服务数成正比）
        Map<String, McpSyncClient> ok = new LinkedHashMap<>();
        Map<String, String> bad = new LinkedHashMap<>();
        for (McpUserPool.ConnectTarget target : targets) {
            reconnectTarget(uid, target, ok, bad);
        }
        commitRetryResults(pool, targets, ok, bad);
        publish(uid);
    }

    private List<McpUserPool.ConnectTarget> prepareRetryTargets(McpUserPool pool, List<McpSyncClient> stale) {
        List<McpUserPool.ConnectTarget> targets = new ArrayList<>();
        synchronized (pool) {
            for (UserMcp row : pool.rows) {
                if (!needsRetry(pool, row)) {
                    continue;
                }
                String name = row.getName();
                stale.addAll(pool.detachServer(name));
                pool.states.put(name, "connecting");
                pool.specs.put(name, McpCodecs.specOf(row));
                targets.add(new McpUserPool.ConnectTarget(row, pool.bumpToken(name)));
            }
        }
        return targets;
    }

    private boolean needsRetry(McpUserPool pool, UserMcp row) {
        if (!Integer.valueOf(1).equals(row.getEnabled())) {
            return false;
        }
        String name = row.getName();
        if (name == null || name.isBlank() || row.getUrl() == null || row.getUrl().isBlank()) {
            return false;
        }
        if ("connected".equals(pool.states.get(name)) && pool.clients.get(name) != null) {
            return false;
        }
        // 后台任务正在连，别重复建连（会互踩+泄漏连接）
        return !"connecting".equals(pool.states.get(name));
    }

    private void reconnectTarget(String uid, McpUserPool.ConnectTarget target,
                                 Map<String, McpSyncClient> ok, Map<String, String> bad) {
        UserMcp row = target.row();
        String name = row.getName();
        String type = row.getType() == null || row.getType().isBlank() ? "streamable" : row.getType();
        McpSyncClient client = null;
        try {
            client = support.connect(name, row.getUrl(), type, support.headersOf(row));
            client.initialize();
            ok.put(name, client);
            log.info("[MCP] uid={} server {} 刷新时重连成功", uid, name);
        } catch (Exception e) {
            if (client != null) {
                try {
                    client.closeGracefully();
                } catch (Exception ignore) {
                    // 半初始化的连接，关闭失败无需处理
                }
            }
            bad.put(name, "failed:" + McpCodecs.rootMessage(e));
            log.info("[MCP] uid={} server {} 刷新时重连仍失败: {}", uid, name, McpCodecs.rootMessage(e));
        }
    }

    private void commitRetryResults(McpUserPool pool, List<McpUserPool.ConnectTarget> targets,
                                    Map<String, McpSyncClient> ok, Map<String, String> bad) {
        // 锁内回写：期间配置又变过（该服务的建连代次前进）就丢弃，交给新的对齐流程接管
        List<McpSyncClient> discard = new ArrayList<>();
        synchronized (pool) {
            for (McpUserPool.ConnectTarget target : targets) {
                String name = target.row().getName();
                if (!pool.tokenCurrent(name, target.token())) {
                    McpSyncClient c = ok.remove(name);
                    if (c != null) {
                        discard.add(c);
                    }
                    bad.remove(name);
                    continue;
                }
                McpSyncClient c = ok.get(name);
                if (c != null) {
                    pool.clients.put(name, c);
                    pool.states.put(name, "connected");
                }
            }
            bad.forEach(pool.states::put);
        }
        McpCodecs.closeQuietly(discard);
    }

    /**
     * 配置变更（增删改/启停）后立刻对齐连接。按单服务增量：只连新增/被改动的服务、只断已删/
     * 已停用/地址变了的那一个，其余健康连接与在途建连原样保留——任一开关只影响它自己。
     * 立即返回，新建连在后台进行，最终状态由 /status 轮询看到。
     */
    public void refresh(String uid) {
        if (uid == null || uid.isBlank()) {
            return;
        }
        ensureConnections(uid);
    }

    /**
     * 重连某个用户的<b>全部</b>服务（「全部重连」按钮）：整池拆掉按当前配置重建。
     * 立即返回——期间各服务状态为 connecting，由轮询看到最终结果。
     */
    public void reload(String uid) {
        if (uid == null || uid.isBlank()) {
            return;
        }
        McpUserPool pool = pools.computeIfAbsent(uid, k -> new McpUserPool());
        List<McpSyncClient> stale;
        synchronized (pool) {
            stale = pool.detachAll(); // 摘掉全部连接并作废在途任务
            pool.fingerprint = "";    // 清指纹 → ensureConnections 按当前配置整池重连
        }
        McpCodecs.closeQuietly(stale);
        ensureConnections(uid);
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
        if (uid == null || uid.isBlank()) {
            return;
        }
        if (!Integer.valueOf(1).equals(row.getEnabled())) {
            return;// 停用态不建连（启用=自动重连）
        }
        String name = row.getName();
        if (name == null || name.isBlank() || row.getUrl() == null || row.getUrl().isBlank()) {
            return;
        }
        // 先确保池与配置已对齐（含本服务最新配置），指纹未变时只是更新 lastAccess 立即返回
        McpUserPool pool = ensureConnections(uid);
        List<McpSyncClient> stale;
        synchronized (pool) {
            if ("connecting".equals(pool.states.get(name))) {
                return;// 已有在途建连，避免重复互踩+泄漏连接
            }
            // 保证池清单含本服务（状态展示顺序一致），不存在则补一条
            if (!pool.rows.stream().anyMatch(r -> name.equals(r.getName()))) {
                pool.rows = new ArrayList<>(pool.rows);
                pool.rows.add(row);
            }
            // 摘旧连接 + 作废该服务在途任务（detachServer 已 bumpToken 一次）
            stale = pool.detachServer(name);
            pool.states.put(name, "connecting");
            pool.specs.put(name, McpCodecs.specOf(row));
            int token = pool.bumpToken(name); // 再前进一代：本次重连的回写判定用当前代次
            McpUserPool.ConnectTarget target = new McpUserPool.ConnectTarget(row, token);
            pool.tasks.removeIf(Future::isDone);
            pool.tasks.add(connectExecutor.submit(() -> connectAsync(uid, pool, List.of(target))));
        }
        McpCodecs.closeQuietly(stale); // 旧连接锁外关闭：closeGracefully 是远程 IO，不进临界区
    }

    private void publish(String uid) {
        eventHub.publish(TaskChannels.mcp(uid), "mcp_status", Map.of("uid", uid));
    }

    private void evictIdlePools() {
        List<McpSyncClient> stale = new ArrayList<>();
        for (Map.Entry<String, McpUserPool> e : pools.entrySet()) {
            McpUserPool pool = e.getValue();
            if (System.currentTimeMillis() - pool.lastAccess < IDLE_EVICT_MILLIS) {
                continue;
            }
            synchronized (pool) {
                if (System.currentTimeMillis() - pool.lastAccess < IDLE_EVICT_MILLIS) {
                    continue;
                }
                stale.addAll(pool.detachAll());
                log.info("[MCP] 用户 {} 的 MCP 连接池空闲超时已回收", e.getKey());
            }
        }
        McpCodecs.closeQuietly(stale); // 锁外关闭：closeGracefully 是远程 IO，不进临界区
    }
}
