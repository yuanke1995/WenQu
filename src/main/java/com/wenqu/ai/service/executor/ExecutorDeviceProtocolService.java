package com.wenqu.ai.service.executor;

import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.executor.ExecutorService;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.dto.ExecutorRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** 执行器设备令牌协议：ack、心跳、长轮询、结果回传。 */
@Service
@RequiredArgsConstructor
public class ExecutorDeviceProtocolService {
    private final ExecutorService executorService;
    private final ExecutorRegistry registry;

    public ResponseEntity<String> ack(String auth, ExecutorRequest body) {
        ExecutorRegistry.Device device = executorService.authenticate(bearer(auth), false);
        if (device == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String id = body == null || body.getId() == null ? "" : body.getId();
        boolean accepted = registry.ack(device.id(), id);
        return ResponseEntity.ok(JSON.toJSONString(Map.of("accepted", accepted)));
    }

    public ResponseEntity<String> heartbeat(String auth) {
        ExecutorRegistry.Device device = executorService.authenticate(bearer(auth));
        if (device == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        registry.heartbeat(device.id());
        return ResponseEntity.ok(JSON.toJSONString(Map.of("accepted", true)));
    }

    public ResponseEntity<String> poll(String auth, String agentVersion, int wait) throws InterruptedException {
        ExecutorRegistry.Device device = executorService.authenticate(bearer(auth));
        if (device == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        boolean ackCapable = ackCapable(agentVersion);
        ExecutorRegistry.Call call = registry.poll(device.id(), wait, ackCapable);
        if (call == null) {
            return ResponseEntity.noContent().build();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", call.id);
        data.put("op", call.op);
        data.put("args", call.args);
        data.put("deadline", call.deadlineMs);
        return ResponseEntity.ok(JSON.toJSONString(data));
    }

    @SuppressWarnings("unchecked")
    public ResponseEntity<String> result(String auth, String body) {
        ExecutorRegistry.Device device = executorService.authenticate(bearer(auth), false);
        if (device == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        JSONObject payload = JSON.parseObject(body);
        String id = payload.getString("id");
        boolean ok = Boolean.TRUE.equals(payload.getBoolean("ok"));
        ExecutorRegistry.Result result;
        if (ok) {
            JSONObject data = payload.getJSONObject("data");
            result = ExecutorRegistry.Result.ok(data == null ? Map.of() : (Map<String, Object>) data);
        } else {
            JSONObject error = payload.getJSONObject("error");
            result = ExecutorRegistry.Result.fail(
                    error == null ? "E_IO" : error.getString("code"),
                    error == null ? "执行失败" : error.getString("message"));
        }
        boolean accepted = registry.complete(device.id(), id, result);
        return ResponseEntity.ok(JSON.toJSONString(Map.of("accepted", accepted)));
    }

    private static boolean ackCapable(String agentVersion) {
        if (agentVersion == null || agentVersion.isBlank()) {
            return false;
        }
        try {
            return Integer.parseInt(agentVersion.trim()) >= 2;
        } catch (NumberFormatException ignore) {
            return false;
        }
    }

    private static String bearer(String header) {
        if (header == null) {
            return null;
        }
        String h = header.trim();
        return h.startsWith("Bearer ") ? h.substring(7).trim() : h;
    }
}
