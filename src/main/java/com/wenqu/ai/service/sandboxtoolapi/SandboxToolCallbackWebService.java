package com.wenqu.ai.service.sandboxtoolapi;

import com.wenqu.ai.agent.runcode.RunCodeBridge;
import com.wenqu.ai.agent.runcode.RunLimitException;
import com.wenqu.ai.agent.runcode.RunTokenRegistry;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SandboxToolCallRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 沙盒脚本回调：运行令牌解析、本轮工具名册校验与守卫调用。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SandboxToolCallbackWebService {

    private static final int MAX_ARGS_CHARS = 20_000;

    private final RunTokenRegistry tokens;

    public ResultJson<Map<String, Object>> toolCall(String runToken, SandboxToolCallRequest body) {
        RunTokenRegistry.Handle h = tokens.resolve(runToken == null ? null : runToken.trim());
        if (h == null) {
            log.warn("[P3B] 子调用被拒：运行凭据无效或已过期");
            return ResultJson.error(401, "运行凭据无效或已过期（脚本的运行已结束或超时）");
        }
        return dispatch(h, body);
    }

    private ResultJson<Map<String, Object>> dispatch(RunTokenRegistry.Handle h, SandboxToolCallRequest body) {
        String tool = toolOf(body);
        if (tool.isEmpty()) return ok(false, "", "缺少 tool 字段");
        String argsJson = argsJsonOf(body == null ? null : body.getArgs());
        if (argsJson == null || argsJson.length() > MAX_ARGS_CHARS) {
            return ok(false, "", "子调用入参过大（上限 " + MAX_ARGS_CHARS + " 字），请把资料先写进沙盒文件再处理");
        }
        if (!allowedTools(h).contains(tool)) {
            log.warn("[P3B] 子调用被拒：工具 {} 不在本轮工具名册（session={}）", tool, h.sessionId());
            return ok(false, "", "本轮没有挂载工具「" + tool + "」，脚本调不到模型也用不了的能力");
        }
        return invoke(h, tool, argsJson);
    }

    private ResultJson<Map<String, Object>> invoke(RunTokenRegistry.Handle h, String tool, String argsJson) {
        try {
            String out = h.bridge().invoke(tool, argsJson);
            return ok(true, out, "");
        } catch (RunLimitException e) {
            log.info("[P3B] 子调用被限制挡下：tool={} {} session={}", tool, e.getMessage(), h.sessionId());
            return ok(false, "", e.getMessage());
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.warn("[P3B] 子调用执行失败：tool={} {} session={}", tool, cause.toString(), h.sessionId());
            return ok(false, "", cause.getMessage() == null ? cause.toString() : cause.getMessage());
        }
    }

    private static String toolOf(SandboxToolCallRequest body) {
        Object toolRaw = body == null ? null : body.getTool();
        return toolRaw == null ? "" : String.valueOf(toolRaw).trim();
    }

    private static Set<String> allowedTools(RunTokenRegistry.Handle h) {
        return h.bridge().callableSpecs().stream()
                .map(RunCodeBridge.Spec::name).collect(Collectors.toSet());
    }

    private static ResultJson<Map<String, Object>> ok(boolean ok, String output, String error) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("output", output == null ? "" : output);
        m.put("error", error == null ? "" : error);
        return ResultJson.ok(m);
    }

    private static String argsJsonOf(Object args) {
        if (args == null) return "{}";
        if (args instanceof String s) return s.isBlank() ? "{}" : s;
        try {
            return com.alibaba.fastjson2.JSON.toJSONString(args);
        } catch (Exception e) {
            return null;
        }
    }
}
