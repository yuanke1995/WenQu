package com.wenqu.ai.executor;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.util.RedisUtil;
import lombok.extern.slf4j.Slf4j;

/**
 * 调用载荷编解码、调用元数据读写、结果回投与投递租约扫描。
 *
 * <p>从 {@link ExecutorRegistry} 抽出：只围绕 Redis 里的调用元数据/结果队列，
 * 不持有设备在线表与虚拟执行器装配。
 */
@Slf4j
final class ExecutorCallChannel {

    private static final int QUEUE_CAPACITY = 512;
    private static final long ACK_TIMEOUT_MS = 15_000;
    private static final long WAITING_TTL_MS = 15_000;
    private static final Duration CALL_TTL = Duration.ofHours(2);
    private static final Duration RESULT_TTL = Duration.ofMinutes(10);

    private static final String P = "wenqu:executor:";
    private static final String QUEUE_KEY = P + "queue:";
    private static final String CALL_KEY = P + "call:";
    private static final String WAITING_KEY = P + "waiting:";
    private static final String RESULTS_KEY = P + "results:";
    private static final String REPLICA_KEY = P + "replica:";
    private static final String STATUS_PENDING = "pending";
    private static final String STATUS_COMPLETED = "completed";
    private static final String STATUS_CANCELLED = "cancelled";

    /** 原子入队：队列到上限就拒绝，避免多副本并发下 LLEN 判断与 LPUSH 之间被插队。 */
    private static final DefaultRedisScript<Long> ENQUEUE = new DefaultRedisScript<>(
            "if redis.call('llen', KEYS[1]) >= tonumber(ARGV[2]) then return 0 end "
                    + "redis.call('lpush', KEYS[1], ARGV[1]) "
                    + "redis.call('expire', KEYS[1], 7200) return 1",
            Long.class);

    private final RedisUtil redisUtil;
    private final String replicaId;
    private final Map<String, ExecutorRegistry.Call> pending;

    ExecutorCallChannel(RedisUtil redisUtil, String replicaId,
                        Map<String, ExecutorRegistry.Call> pending) {
        this.redisUtil = redisUtil;
        this.replicaId = replicaId;
        this.pending = pending;
    }

    /** 一次待执行调用的载荷 JSON。 */
    static String payloadJson(ExecutorRegistry.Call call) {
        JSONObject o = new JSONObject();
        o.put("id", call.id);
        o.put("executorId", call.executorId);
        o.put("owner", call.owner);
        o.put("op", call.op);
        o.put("args", call.args);
        o.put("deadline", call.deadlineMs);
        return o.toJSONString();
    }

    Long enqueue(String executorId, String payload) {
        return redisUtil.execute(ENQUEUE, List.of(QUEUE_KEY + executorId),
                payload, String.valueOf(QUEUE_CAPACITY));
    }

    /** 解析并校验一条出队载荷；不可投递（坏包/非 pending/等待方离线/超时）返回 null。 */
    ExecutorRegistry.Call decodeReadyCall(String raw, boolean ackCapable) {
        JSONObject o;
        try {
            o = JSON.parseObject(raw);
        } catch (Exception e) {
            log.warn("[EXECUTOR] 丢弃不可解析的调用: {}", e.getMessage());
            return null;
        }
        String id = o.getString("id");
        Map<String, String> meta = callMeta(id);
        if (meta == null){ return null; }
        String status = meta.getOrDefault("status", STATUS_PENDING);
        if (!STATUS_PENDING.equals(status)){ return null; }
        String owner = meta.get("owner");
        if (!ownerAlive(owner)) {
            cancelMeta(id, "等待方已离线");
            return null;
        }
        long deadline = asLong(meta.get("deadline"));
        if (deadline > 0 && System.currentTimeMillis() >= deadline) {
            cancelMeta(id, "等待时限已过");
            return null;
        }
        long attempts = asLong(meta.get("attempts")) + 1;
        redisUtil.hashPut(CALL_KEY + id, "dispatchedAt", String.valueOf(System.currentTimeMillis()));
        redisUtil.hashPut(CALL_KEY + id, "attempts", String.valueOf(attempts));
        redisUtil.hashPut(CALL_KEY + id, "acked", "0");
        redisUtil.hashPut(CALL_KEY + id, "ackCapable", ackCapable ? "1" : "0");
        redisUtil.expire(CALL_KEY + id, CALL_TTL);
        Map<String, Object> args = o.getJSONObject("args") == null
                ? Map.of() : o.getJSONObject("args");
        return new ExecutorRegistry.Call(id, o.getString("executorId"), owner, o.getString("op"), args,
                o.getLongValue("deadline"));
    }

    /** 执行器确认收到调用：必须 owner 的等待方租约仍在、调用仍未完成且未过 deadline。 */
    boolean ack(String executorId, String callId) {
        Map<String, String> meta = callMeta(callId);
        if (meta == null){ return false; }
        if (executorId != null && !executorId.equals(meta.get("executorId"))){ return false; }
        if (!"pending".equals(meta.getOrDefault("status", "pending"))){ return false; }
        if (!ownerAlive(meta.get("owner"))){ return false; }
        long deadline = asLong(meta.get("deadline"));
        if (deadline > 0 && System.currentTimeMillis() >= deadline){ return false; }
        if (!Boolean.TRUE.equals(redisUtil.hasKey(WAITING_KEY + callId))){ return false; }
        redisUtil.hashPut(CALL_KEY + callId, "acked", "1");
        redisUtil.expire(CALL_KEY + callId, CALL_TTL);
        return true;
    }

    /** 回传结果：校验设备归属后按 owner 回投。 */
    boolean complete(String executorId, String callId, ExecutorRegistry.Result result) {
        Map<String, String> meta = callMeta(callId);
        if (meta == null){ return false; }
        if (executorId != null && !executorId.equals(meta.get("executorId"))){ return false; }
        if ("completed".equals(meta.get("status"))){ return false; }
        String owner = meta.get("owner");
        redisUtil.hashPut(CALL_KEY + callId, "status", "completed");
        redisUtil.hashPut(CALL_KEY + callId, "completedAt", String.valueOf(System.currentTimeMillis()));
        redisUtil.expire(CALL_KEY + callId, CALL_TTL);
        redisUtil.deleteObject(WAITING_KEY + callId);

        ExecutorRegistry.Call local = pending.remove(callId);
        if (local != null) {
            local.future.complete(result);
            return true;
        }
        JSONObject msg = new JSONObject();
        msg.put("callId", callId);
        msg.put("ok", result.ok());
        msg.put("data", result.data());
        msg.put("code", result.code());
        msg.put("message", result.message());
        redisUtil.listLeftPush(RESULTS_KEY + owner, msg.toJSONString());
        redisUtil.expire(RESULTS_KEY + owner, RESULT_TTL);
        return true;
    }

    /** 取消一个调用（内部使用；执行器侧会因 ack 失败而跳过执行）。 */
    boolean cancel(String callId, String reason) {
        Map<String, String> meta = callMeta(callId);
        if (meta == null){ return false; }
        String owner = meta.get("owner");
        cancelMeta(callId, reason);
        ExecutorRegistry.Call local = pending.remove(callId);
        if (local != null) {
            local.future.complete(ExecutorRegistry.Result.fail("E_TIMEOUT", reason));
        } else {
            JSONObject msg = new JSONObject();
            msg.put("callId", callId);
            msg.put("ok", false);
            msg.put("code", "E_TIMEOUT");
            msg.put("message", reason);
            redisUtil.listLeftPush(RESULTS_KEY + owner, msg.toJSONString());
            redisUtil.expire(RESULTS_KEY + owner, RESULT_TTL);
        }
        return true;
    }

    /** 处理一条结果消息（从队列取出后调用）；返回值无意义。 */
    private void handleResult(String raw) {
        JSONObject msg = JSON.parseObject(raw);
        String callId = msg.getString("callId");
        ExecutorRegistry.Call call = callId == null ? null : pending.remove(callId);
        if (call == null){ return; }// owner 已重启/已超时：结果留档在 Redis，没人接
        ExecutorRegistry.Result result;
        if (msg.getBooleanValue("ok")) {
            JSONObject data = msg.getJSONObject("data");
            result = ExecutorRegistry.Result.ok(data == null ? Map.of() : data);
        } else {
            result = ExecutorRegistry.Result.fail(msg.getString("code"), msg.getString("message"));
        }
        call.future.complete(result);
    }

    /** 阻塞式结果回投循环（BRPOP 1s 超时）：有结果即刻处理，不再 200ms 轮询。 */
    void resultPumpLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                String raw = redisUtil.listRightPopBlocking(RESULTS_KEY + replicaId, Duration.ofSeconds(1));
                if (raw != null){ handleResult(raw); }
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()){ break; }
                log.warn("[EXECUTOR] 结果回投处理异常: {}", e.getMessage());
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    void deliveryReaper() {
        long now = System.currentTimeMillis();
        for (ExecutorRegistry.Call call : List.copyOf(pending.values())) {
            try {
                Map<String, String> meta = callMeta(call.id);
                if (meta == null) {
                    // 元数据丢了（Redis 淘汰/清理）：这条 future 不可能再被结果唤醒，当场收尾
                    pending.remove(call.id, call);
                    call.future.complete(ExecutorRegistry.Result.fail("E_CANCELLED", "调用元数据已失效"));
                    continue;
                }
                if (STATUS_COMPLETED.equals(meta.get("status"))) {
                    // 结果可能正在 owner 的结果队列里，resultPump 会完成 future；这里不能提前删
                    continue;
                }
                if (STATUS_CANCELLED.equals(meta.get("status"))) {
                    pending.remove(call.id, call);
                    call.future.complete(ExecutorRegistry.Result.fail("E_TIMEOUT", "调用已取消"));
                    continue;
                }
                long deadline = asLong(meta.get("deadline"));
                if (deadline > 0 && now >= deadline) {
                    pending.remove(call.id, call);
                    cancelMeta(call.id, "等待超时");
                    call.future.complete(ExecutorRegistry.Result.fail("E_TIMEOUT", "本机执行器超时未返回（" + call.op + "）"));
                    continue;
                }
                // owner 活着：续等待方租约；这是执行器 ack 放行的依据
                redisUtil.expire(WAITING_KEY + call.id, Duration.ofMillis(WAITING_TTL_MS));
                if ("1".equals(meta.get("acked"))){ continue; }
                // 旧 agent 不会 ack：不按 ack 超时重投，否则会重复执行；等它自己回结果或到 deadline
                if (!"1".equals(meta.getOrDefault("ackCapable", "0"))){ continue; }
                long dispatchedAt = asLong(meta.get("dispatchedAt"));
                if (dispatchedAt > 0 && now - dispatchedAt >= ACK_TIMEOUT_MS) {
                    Long queued = enqueue(call.executorId, payloadJson(call));
                    if (queued == null || queued == 0L) {
                        pending.remove(call.id, call);
                        cancelMeta(call.id, "执行器繁忙");
                        call.future.complete(ExecutorRegistry.Result.fail("E_BUSY", "本机执行器繁忙，请稍后重试"));
                    } else {
                        redisUtil.hashPut(CALL_KEY + call.id, "dispatchedAt", "0");
                        log.warn("[EXECUTOR] 调用 {} 未收到 ack，已重新入队", call.id);
                    }
                }
            } catch (Exception e) {
                log.warn("[EXECUTOR] 投递租约扫描异常 call={}: {}", call.id, e.getMessage());
            }
        }
    }

    private Map<String, String> callMeta(String callId) {
        try {
            Map<String, String> raw = redisUtil.hashEntries(CALL_KEY + callId);
            if (raw == null || raw.isEmpty()){ return null; }
            Map<String, String> out = new LinkedHashMap<>();
            raw.forEach((k, v) -> out.put(k, v == null ? "" : v));
            return out;
        } catch (Exception e) {
            log.warn("[EXECUTOR] 读取调用元数据失败 call={}: {}", callId, e.getMessage());
            return null;
        }
    }

    private boolean ownerAlive(String owner) {
        if (owner == null || owner.isBlank()){ return false; }
        try {
            return Boolean.TRUE.equals(redisUtil.hasKey(REPLICA_KEY + owner));
        } catch (Exception e) {
            return false;
        }
    }

    void cancelMeta(String callId, String reason) {
        try {
            redisUtil.hashPut(CALL_KEY + callId, "status", "cancelled");
            redisUtil.hashPut(CALL_KEY + callId, "cancelReason", reason == null ? "" : reason);
            redisUtil.expire(CALL_KEY + callId, CALL_TTL);
            redisUtil.deleteObject(WAITING_KEY + callId);
        } catch (Exception e) {
            log.warn("[EXECUTOR] 取消调用元数据失败 call={}: {}", callId, e.getMessage());
        }
    }

    private static long asLong(String v) {
        try {
            return v == null || v.isBlank() ? 0L : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
