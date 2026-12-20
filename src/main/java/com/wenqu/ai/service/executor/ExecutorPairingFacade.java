package com.wenqu.ai.service.executor;

import com.wenqu.ai.dto.ExecutorRequest;
import com.wenqu.ai.executor.ExecutorPairingService;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** 执行器授权码配对：申请、轮询兑换、查看待确认、确认授权。 */
@Service
@RequiredArgsConstructor
public class ExecutorPairingFacade {
    private final ExecutorPairingService pairing;

    public Map<String, Object> createDeviceCode(ExecutorRequest body, HttpServletRequest request) {
        String name = body == null || body.getName() == null ? "" : body.getName();
        String os = body == null || body.getOs() == null ? "" : body.getOs();
        String ip = request == null ? null : request.getRemoteAddr();
        try {
            return ExecutorResponses.ok(pairing.create(name, os, ip));
        } catch (ExecutorPairingService.PairingException e) {
            return ExecutorResponses.fail(e.code(), e.getMessage());
        }
    }

    public Map<String, Object> deviceCodeToken(ExecutorRequest body) {
        String deviceCode = body == null || body.getDeviceCode() == null ? "" : body.getDeviceCode();
        ExecutorPairingService.Redeemed redeemed = pairing.redeem(deviceCode);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", redeemed.status().name().toLowerCase());
        data.put("name", redeemed.name());
        if (redeemed.token() != null) {
            data.put("token", redeemed.token());
            data.put("executorId", redeemed.executorId());
            data.put("uid", redeemed.uid());
        }
        return ExecutorResponses.ok(data);
    }

    public Map<String, Object> readDeviceCode(String code) {
        try {
            return ExecutorResponses.ok(infoData(pairing.lookup(code, RequestUser.uid())));
        } catch (ExecutorPairingService.PairingException e) {
            return ExecutorResponses.fail(e.code(), e.getMessage());
        }
    }

    public Map<String, Object> approveDeviceCode(ExecutorRequest body) {
        String code = body == null || body.getCode() == null ? "" : body.getCode();
        try {
            return ExecutorResponses.ok(infoData(pairing.approve(code, RequestUser.uid())));
        } catch (ExecutorPairingService.PairingException e) {
            return ExecutorResponses.fail(e.code(), e.getMessage());
        }
    }

    private static Map<String, Object> infoData(ExecutorPairingService.Info info) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userCode", info.userCode());
        data.put("name", info.name());
        data.put("os", info.os());
        data.put("expiresAt", info.expiresAt());
        data.put("status", info.status().name().toLowerCase());
        return data;
    }
}
