package com.wenqu.ai.service.executor;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import com.wenqu.ai.dto.ExecutorRequest;
import com.wenqu.ai.executor.ExecutorPairingService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.protocol.ExecutorDeviceCodeVo;
import com.wenqu.ai.vo.protocol.ExecutorDeviceInfoVo;
import com.wenqu.ai.vo.protocol.ExecutorEnvelopeVo;
import lombok.RequiredArgsConstructor;

/** 执行器授权码配对：申请、轮询兑换、查看待确认、确认授权。 */
@Service
@RequiredArgsConstructor
public class ExecutorPairingFacade {
    private final ExecutorPairingService pairing;

    public ExecutorEnvelopeVo createDeviceCode(ExecutorRequest body, HttpServletRequest request) {
        String name = body == null || body.getName() == null ? "" : body.getName();
        String os = body == null || body.getOs() == null ? "" : body.getOs();
        String ip = request == null ? null : request.getRemoteAddr();
        try {
            return ExecutorResponses.ok(pairing.create(name, os, ip));
        } catch (ExecutorPairingService.PairingException e) {
            return ExecutorResponses.fail(e.code(), e.getMessage());
        }
    }

    public ExecutorEnvelopeVo deviceCodeToken(ExecutorRequest body) {
        String deviceCode = body == null || body.getDeviceCode() == null ? "" : body.getDeviceCode();
        ExecutorPairingService.Redeemed redeemed = pairing.redeem(deviceCode);
        ExecutorDeviceCodeVo data = new ExecutorDeviceCodeVo(redeemed.status().name().toLowerCase(),
                redeemed.name(), redeemed.token(), redeemed.executorId(), redeemed.uid());
        return ExecutorResponses.ok(data);
    }

    public ExecutorEnvelopeVo readDeviceCode(String code) {
        try {
            return ExecutorResponses.ok(infoData(pairing.lookup(code, RequestUser.uid())));
        } catch (ExecutorPairingService.PairingException e) {
            return ExecutorResponses.fail(e.code(), e.getMessage());
        }
    }

    public ExecutorEnvelopeVo approveDeviceCode(ExecutorRequest body) {
        String code = body == null || body.getCode() == null ? "" : body.getCode();
        try {
            return ExecutorResponses.ok(infoData(pairing.approve(code, RequestUser.uid())));
        } catch (ExecutorPairingService.PairingException e) {
            return ExecutorResponses.fail(e.code(), e.getMessage());
        }
    }

    private static ExecutorDeviceInfoVo infoData(ExecutorPairingService.Info info) {
        return new ExecutorDeviceInfoVo(info.userCode(), info.name(), info.os(), info.expiresAt(),
                info.status().name().toLowerCase());
    }
}
