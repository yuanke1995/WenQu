package com.wenqu.ai.executor;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import com.wenqu.ai.util.RedisUtil;
import lombok.extern.slf4j.Slf4j;

/**
 * 本机执行器的连接登记表（Redis 版）。
 *
 * <p>执行器在用户电脑上主动长轮询，服务端<b>不开任何入站端口</b>；一次工具调用 =
 * 往 Redis 队列放一条调用 → 任意副本把调用交给执行器 → 执行器回传结果 →
 * 发起调用的那个副本拿到 CompletableFuture。
 *
 * <p>为什么不再用进程内队列：多副本部署时负载均衡会把 poll 和 enqueue 分到不同实例，
 * 进程内队列永远取不到。现在队列、在线状态、ack、结果路由都在 Redis：
 * <ul>
 *   <li>调用方副本是这次调用的 <b>owner</b>，负责等待 future、续期“等待方租约”、超时取消；</li>
 *   <li>任意副本都能 poll 并交给执行器；执行器 ack 时由任意副本校验 owner 租约仍然有效；</li>
 *   <li>结果由任意副本接收，按 owner 投到 Redis 结果队列，owner 的后台泵完成 future。</li>
 * </ul>
 *
 * <p><b>进程重启的语义</b>：owner 重启后 future 已随进程消失，等待方租约在 45s 内过期；
 * 执行器 ack 时租约已失效，调用不会被执行——宁可这轮失败，也不让文件在“没人等结果”时被改。
 * 已发出的结果短暂保留在 Redis，便于排障，但不会再自动接回已死的那一轮。
 *
 * <p>队列上限、deadline、ack 重投与结果回投都沿用原单机版的语义，只是搬到了共享存储。
 */
@Service
@Slf4j
public class ExecutorRegistry {
    /** 超过这个时间没来轮询/心跳就视为离线（执行器每 25s 轮询、20s 心跳，留 2 倍余量） */
    private static final long ONLINE_WINDOW_MS = 70_000;

    private static final long WAITING_TTL_MS = 15_000;
    private static final Duration CALL_TTL = Duration.ofHours(2);

    private static final String P = "wenqu:executor:";
    private static final String ONLINE_KEY = P + "online:";
    private static final String QUEUE_KEY = P + "queue:";
    private static final String CALL_KEY = P + "call:";
    private static final String WAITING_KEY = P + "waiting:";
    private static final String RESULTS_KEY = P + "results:";
    private static final String REPLICA_KEY = P + "replica:";

    public record Device(String id, String uid, String name, String os) {
    }

    public record Result(boolean ok, Map<String, Object> data, String code, String message) {
        public static Result ok(Map<String, Object> data) {
            return new Result(true, data, null, null);
        }

        public static Result fail(String code, String message) {
            return new Result(false, null, code, message);
        }
    }

    /**
     * 虚拟执行器：不是一台真实设备，而是本进程内一个把 op 翻译成别的通道的执行器
     * （目前是 SSH 远端主机：{@code ssh:<hostId>}）。
     *
     * <p>为什么加这一层：`ExecutorFilesystem`（模型工具）与 `ExecutorFiles`（文件页）已经有一套完整的
     * op 协议；SSH 只要实现同一套 op，就能零改动复用文件页、预览、下载、HITL 与权限档位。
     */
    public interface VirtualExecutor {
        boolean online();

        Result execute(String op, Map<String, Object> args);

        default void close() {
        }
    }

    /** 虚拟执行器的按需装配口：{@code ssh:<hostId>} → {@link VirtualExecutor}；不认识返回 null。 */
    public interface VirtualExecutorProvider {
        VirtualExecutor resolve(String virtualId);
    }

    /** 一次待执行的调用；owner 是发起这次调用、持有等待 future 的副本。 */
    public static final class Call {
        public final String id;
        public final String executorId;
        public final String owner;
        public final String op;
        public final Map<String, Object> args;
        public final long deadlineMs;
        public final CompletableFuture<Result> future = new CompletableFuture<>();

        Call(String executorId, String owner, String op, Map<String, Object> args, long deadlineMs) {
            this(UUID.randomUUID().toString().replace("-", ""), executorId, owner, op, args, deadlineMs);
        }

        Call(String id, String executorId, String owner, String op, Map<String, Object> args, long deadlineMs) {
            this.id = id == null || id.isBlank()
                    ? UUID.randomUUID().toString().replace("-", "") : id;
            this.executorId = executorId;
            this.owner = owner;
            this.op = op;
            this.args = args;
            this.deadlineMs = deadlineMs;
        }

    }

    public record Paired(Device device, String token) {
    }

    private final RedisUtil redisUtil;
    private final String replicaId;
    private final Map<String, Device> devices = new ConcurrentHashMap<>();
    /** 本副本发起、正在等待结果的调用；future 只存在于这个进程里。 */
    private final Map<String, Call> pending = new ConcurrentHashMap<>();

    /** 虚拟执行器（SSH 远端主机）的装配与调用。 */
    private final VirtualExecutorInvoker virtualInvoker = new VirtualExecutorInvoker();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVirtualProvider(VirtualExecutorProvider provider) {
        virtualInvoker.setProvider(provider);
    }

    /** 取/按需装配虚拟执行器；非虚拟 id 返回 null（走原来的 Redis 设备通道）。 */
    private VirtualExecutor virtualOf(String virtualId) {
        return virtualInvoker.lookup(virtualId);
    }

    /** 主机被改/删时清缓存（下一次调用重新装配）。 */
    public void invalidateVirtual(String virtualId) {
        virtualInvoker.invalidate(virtualId);
    }

    /** 副本租约续期与后台定时泵。 */
    private final ExecutorLeaseScheduler leaseScheduler;
    /** 调用载荷编解码、元数据与结果回投。 */
    private final ExecutorCallChannel callChannel;

    public ExecutorRegistry(RedisUtil redisUtil) {
        this.redisUtil = redisUtil;
        this.replicaId = ExecutorIdentity.resolveReplicaId();
        this.leaseScheduler = new ExecutorLeaseScheduler(redisUtil, replicaId);
        this.callChannel = new ExecutorCallChannel(redisUtil, replicaId, pending);
    }

    // ==================== 生命周期 ====================

    @PostConstruct
    void start() {
        leaseScheduler.start(callChannel::resultPumpLoop, callChannel::deliveryReaper);
    }

    @PreDestroy
    void stop() {
        leaseScheduler.stop();
        virtualInvoker.shutdown();
    }

    // ==================== 设备登记 / 在线 ====================

    public Paired register(String uid, String name, String os) {
        String id = ExecutorIdentity.newDeviceId();
        String token = ExecutorIdentity.newToken();
        Device device = new Device(id, uid, name == null || name.isBlank() ? "我的电脑" : name, os);
        devices.put(id, device);
        // 登记不等于在线：只有执行器发起轮询/心跳才更新在线键
        try {
            redisUtil.deleteObject(ONLINE_KEY + id);
        } catch (Exception e) {
            log.warn("[EXECUTOR] 清理在线键失败: {}", e.getMessage());
        }
        log.info("[EXECUTOR] 设备已登记 uid={} id={} name={}", uid, id, device.name());
        return new Paired(device, token);
    }

    public void restore(Device device) {
        devices.put(device.id(), device);
    }

    public Device byId(String id) {
        return id == null ? null : devices.get(id);
    }

    public boolean online(String executorId) {
        if (executorId == null || executorId.isBlank()){ return false; }
        // 虚拟执行器（SSH 远端主机）不走 Redis 在线键：其“在线”由主机状态决定。
        VirtualExecutor v = virtualOf(executorId);
        if (v != null) {
            try {
                return v.online();
            } catch (Exception e) {
                log.warn("[EXECUTOR] 虚拟执行器在线判定失败 {}（按离线处理）: {}", executorId, e.getMessage());
                return false;
            }
        }
        try {
            return Boolean.TRUE.equals(redisUtil.hasKey(ONLINE_KEY + executorId));
        } catch (Exception e) {
            log.warn("[EXECUTOR] 在线状态查询失败（按离线处理）: {}", e.getMessage());
            return false;
        }
    }

    /** 执行器心跳/轮询时刷新共享在线键。 */
    public void heartbeat(String executorId) {
        if (executorId == null){ return; }
        try {
            redisUtil.setString(ONLINE_KEY + executorId, replicaId, Duration.ofMillis(ONLINE_WINDOW_MS));
        } catch (Exception e) {
            log.warn("[EXECUTOR] 在线键刷新失败: {}", e.getMessage());
        }
    }

    public void unregister(String executorId) {
        devices.remove(executorId);
        try {
            redisUtil.deleteObject(ONLINE_KEY + executorId);
            redisUtil.deleteObject(QUEUE_KEY + executorId);
        } catch (Exception e) {
            log.warn("[EXECUTOR] 清理设备 Redis 键失败: {}", e.getMessage());
        }
        for (Call call : List.copyOf(pending.values())) {
            if (executorId.equals(call.executorId)) {
                pending.remove(call.id, call);
                callChannel.cancelMeta(call.id, "执行器已离线或被撤销");
                call.future.complete(Result.fail("E_EXECUTOR_OFFLINE", "本机执行器已离线或被撤销"));
            }
        }
    }

    // ==================== 调用方：入队 + 等待 ====================

    /**
     * 服务端发起一次工具调用并等待结果。
     *
     * @param timeoutMs 等待上限；执行器侧另收到比它少 1s 的 deadline，超时不会晚到落盘
     */
    public Result call(String executorId, String op, Map<String, Object> args, long timeoutMs) {
        // 虚拟执行器（SSH 远端主机）：本进程直接执行，不走 Redis 队列。
        VirtualExecutor virtual = virtualOf(executorId);
        if (virtual != null) {
            if (!online(executorId)) {
                return Result.fail("E_EXECUTOR_OFFLINE", "SSH 主机不可用（已停用或未配置）");
            }
            return virtualInvoker.invoke(executorId, virtual, op, args, timeoutMs);
        }
        return callRemote(executorId, op, args, timeoutMs);
    }

    /** 经 Redis 队列发起一次远程执行器调用并等待结果。 */
    private Result callRemote(String executorId, String op, Map<String, Object> args, long timeoutMs) {
        if (!online(executorId)) {
            return Result.fail("E_EXECUTOR_OFFLINE", "本机执行器不在线，请在那台电脑上启动后再试");
        }
        long deadlineMs = System.currentTimeMillis() + Math.max(5_000, timeoutMs - 1_000);
        Call call = new Call(executorId, replicaId, op, args, deadlineMs);
        pending.put(call.id, call);
        try {
            Map<String, String> meta = new LinkedHashMap<>();
            meta.put("executorId", executorId);
            meta.put("owner", replicaId);
            meta.put("op", op);
            meta.put("deadline", String.valueOf(deadlineMs));
            meta.put("createdAt", String.valueOf(System.currentTimeMillis()));
            meta.put("status", "pending");
            meta.put("acked", "0");
            meta.put("attempts", "0");
            meta.put("dispatchedAt", "0");
            redisUtil.hashPutAll(CALL_KEY + call.id, meta);
            redisUtil.expire(CALL_KEY + call.id, CALL_TTL);
            // 等待方租约：owner 活着才续期；重启后过期，执行器 ack 会被拒，调用不会执行
            redisUtil.setString(WAITING_KEY + call.id, replicaId, Duration.ofMillis(WAITING_TTL_MS));
            Long queued = callChannel.enqueue(executorId, ExecutorCallChannel.payloadJson(call));
            if (queued == null || queued == 0L) {
                pending.remove(call.id, call);
                callChannel.cancelMeta(call.id, "执行器繁忙");
                return Result.fail("E_BUSY", "本机执行器繁忙，请稍后重试");
            }
            return call.future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.remove(call.id, call);
            callChannel.cancelMeta(call.id, "等待超时");
            return Result.fail("E_TIMEOUT", "本机执行器超时未返回（" + op + "）");
        } catch (Exception e) {
            pending.remove(call.id, call);
            callChannel.cancelMeta(call.id, "调用通道异常");
            log.warn("[EXECUTOR] 调用失败 op={} executor={}: {}", op, executorId, e.getMessage());
            return Result.fail("E_IO", "执行器调用通道异常");
        }
    }

    // ==================== 执行器侧：轮询 / 心跳 / ack / 结果 ====================

    /**
     * 任意副本都能取调用：从共享队列右端取，校验 owner 租约与 deadline 后才交给执行器。
     * <p>这里刻意用短轮询 + sleep，而不是 Redis 阻塞弹出：阻塞命令会占住连接池连接，
     * 设备一多就把 Redis 连接耗尽；HTTP 长轮询的线程本来就要等。
     */
    public Call poll(String executorId, int waitSeconds) throws InterruptedException {
        return poll(executorId, waitSeconds, false);
    }

    /**
     * @param ackCapable 执行器是否支持 v2 的 ack 租约。旧 agent 没有 ack 端点，
     *                   不能按 ack 超时重投（否则 15s 后重复投递、旧 agent 可能重复执行）。
     */
    public Call poll(String executorId, int waitSeconds, boolean ackCapable) throws InterruptedException {
        long until = System.currentTimeMillis() + Math.max(1, Math.min(waitSeconds, 30)) * 1000L;
        String queue = QUEUE_KEY + executorId;
        // 执行器在场，哪怕队列空着也是在线；只在进入轮询时刷一次，别在 25s 里每 250ms 写一次 Redis
        heartbeat(executorId);
        while (System.currentTimeMillis() < until) {
            String raw;
            try {
                raw = redisUtil.listRightPop(queue);
            } catch (Exception e) {
                log.warn("[EXECUTOR] 轮询 Redis 队列失败: {}", e.getMessage());
                throw new IllegalStateException("执行器队列不可用", e);
            }
            if (raw == null) {
                // 50ms 而不是 500ms：这是**每一次**执行器调用的固定附加延迟（建会话目录要连做
                // mkdir 几步，框架建实例时还要连查几个工作区文件，500ms 会叠成数秒）。
                // 空闲时多几次 Redis pop，对这个量级的设备数不算成本。
                Thread.sleep(50);
                continue;
            }
            Call ready = callChannel.decodeReadyCall(raw, ackCapable);
            if (ready != null) {
                return ready;
            }
        }
        return null;
    }

    /**
     * 执行器确认收到调用：必须 owner 的等待方租约仍在、调用仍未完成且未过 deadline。
     * <p>这是“服务重启不执行无等待方调用”的关键闸：owner 重启后 future 消失，等待方租约
     * 45 秒内过期，ack 一律拒绝，执行器据此不执行。
     */
    public boolean ack(String executorId, String callId) {
        return callChannel.ack(executorId, callId);
    }

    /**
     * 回传结果：任意副本接收，校验设备归属后按 owner 回投。
     * <p>owner 还在本进程等，就直接完成 future；不在（另一副本/已重启）就进 owner 的结果队列，
     * 由 owner 的 resultPump 完成。结果队列 10 分钟过期，够排障但不长期留原文。
     */
    public boolean complete(String executorId, String callId, Result result) {
        return callChannel.complete(executorId, callId, result);
    }

    /** 取消一个调用（内部使用；执行器侧会因 ack 失败而跳过执行）。 */
    public boolean cancel(String callId, String reason) {
        return callChannel.cancel(callId, reason);
    }

    // ==================== owner 后台：结果泵 / 投递租约 ====================

    // ==================== Redis 小工具 ====================

}
