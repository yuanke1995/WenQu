package com.wenqu.ai.service.sandbox;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SandboxRunRequest;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.sandbox.SandboxRunResultVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 沙盒内执行代码（回答内代码块「在沙盒中运行」）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SandboxRunService {
    private static final Map<String, String[]> LANGS = Map.of(
            "python", new String[] { "python3", ".py" },
            "python3", new String[] { "python3", ".py" },
            "node", new String[] { "node", ".js" },
            "javascript", new String[] { "node", ".js" },
            "js", new String[] { "node", ".js" },
            "bash", new String[] { "bash", ".sh" },
            "sh", new String[] { "sh", ".sh" },
            "shell", new String[] { "sh", ".sh" });
    private static final int MAX_TIMEOUT_SECONDS = 60;
    private static final int DEFAULT_TIMEOUT_SECONDS = 30;
    private static final int MAX_CODE_CHARS = 100_000;

    private final SandboxAccessGuard guard;
    private final SandboxService sandboxService;

    public ResultJson<SandboxRunResultVo> run(SandboxRunRequest body) {
        if (!guard.enabled()) {
            return ResultJson.error("沙盒 API 未开启，请先在设置页开启「沙盒 API 与工作流节点」");
        }
        String sessionId = str(body == null ? null : body.getSessionId());
        String language = str(body == null ? null : body.getLanguage());
        String code = str(body == null ? null : body.getCode());
        String error = validate(language, sessionId, code);
        if (error != null) {
            return ResultJson.error(error);
        }
        String[] lang = LANGS.get(language.toLowerCase(Locale.ROOT));
        int timeout = intOf(body == null ? null : body.getTimeout(), DEFAULT_TIMEOUT_SECONDS, 1, MAX_TIMEOUT_SECONDS);
        return execute(sessionId, language, code, lang, timeout);
    }

    private static String validate(String language, String sessionId, String code) {
        if (sessionId.isBlank()) {
            return "缺少会话上下文，无法在沙盒中运行";
        }
        if (code.isBlank()) {
            return "代码为空";
        }
        if (code.length() > MAX_CODE_CHARS) {
            return "代码过长（超过 " + MAX_CODE_CHARS + " 字符）";
        }
        if (LANGS.get(language.toLowerCase(Locale.ROOT)) == null) {
            return "暂不支持在沙盒中运行 " + language + "（支持 python / node / bash）";
        }
        return null;
    }

    private ResultJson<SandboxRunResultVo> execute(String sessionId, String language, String code,
                                                   String[] lang, int timeout) {
        String uid = RequestUser.uid();
        String file = "/tmp/wq_run_" + System.currentTimeMillis() + "_"
                + UUID.randomUUID().toString().substring(0, 8) + lang[1];
        long began = System.currentTimeMillis();
        try {
            ProvisionerSandboxBackend backend = sandboxService.backend(sessionId, uid);
            backend.putFile(file, code);
            ProvisionerSandboxBackend.ExecuteResponse resp = backend.execute(lang[0] + " " + file, timeout);
            return ResultJson.ok(new SandboxRunResultVo(resp.exitCode(),
                    resp.output() == null ? "" : resp.output(), resp.truncated(),
                    System.currentTimeMillis() - began));
        } catch (Exception e) {
            log.warn("[SANDBOX] 运行失败 (session={}, lang={}): {}", sessionId, language, e.getMessage());
            return ResultJson.error("沙盒运行失败："
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private static String str(String v) {
        return v == null ? "" : v;
    }

    private static int intOf(Object raw, int def, int min, int max) {
        if (raw == null) {
            return def;
        }
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(String.valueOf(raw))));
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
