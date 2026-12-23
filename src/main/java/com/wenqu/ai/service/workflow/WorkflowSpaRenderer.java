package com.wenqu.ai.service.workflow;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.util.SsrfGuard;

/**
 * SPA 渲染抓取（从 {@link WorkflowHttpNode} 抽出）：把 Playwright 脚本放进沙盒，用无头 Chromium
 * 加载页面、等 networkidle 后取渲染后 DOM。
 *
 * <p>为什么必须走沙盒：渲染要真浏览器，JVM 里没有；沙盒内发起的请求 JVM 的 SSRF 守卫管不到，
 * 所以<b>主 URL 仍要先过 {@link SsrfGuard}</b>，脚本与注入文件用 putFile（覆盖语义 + /tmp 可写 + fail-loud）。
 *
 * <p>边界如实标注：目标站点有反爬（无头浏览器指纹被 WAF 识别）时照样拿不到（如百度系返回 403
 * 安全验证页）——渲染抓取解决「JS 渲染」，不解决「反爬」。
 */
final class WorkflowSpaRenderer {

    /** SPA 壳判定：原始 HTML 超过该长度必有真实内容，不再做特征匹配 */
    private static final int SPA_SHELL_MAX_CHARS = 4_096;

    /** 进 state 的正文截断（与普通 HTTP 模式同口径） */
    private static final int HTTP_BODY_STATE_CHARS = 20_000;

    /**
     * 渲染脚本：URL 由引擎以 JSON 字符串字面量嵌入（Jackson 转义，防注入）；输出 ensure_ascii（默认），
     * 全 ASCII——沙盒 execute 有 maxOutputBytes（默认 256KB）截断，正文预截 3 万字符（约 ≤180KB）
     * 保证 JSON 完整可解析；总结场景下游 clean 只取 6 千字符文本，够用。
     */
    private static final String RENDER_PY = """
            import json
            from playwright.sync_api import sync_playwright

            url = __URL_JSON__
            try:
                with sync_playwright() as p:
                    browser = p.chromium.launch(headless=True, channel="chromium",
                        args=["--no-sandbox", "--disable-dev-shm-usage",
                            "--disable-blink-features=AutomationControlled"])
                    ctx = browser.new_context(
                        user_agent="Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
                                + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                        locale="zh-CN", timezone_id="Asia/Shanghai",
                        viewport={"width": 1440, "height": 900})
                    # 隐藏 webdriver 指纹：只帮「仅做 JS 指纹检测」的站点；强 WAF（百度安全验证等
                    # 弹交互验证码的）属站方明确的真人要求，不做验证码绕过
                    ctx.add_init_script("Object.defineProperty(navigator, 'webdriver', "
                        + "{get: () => undefined}); window.chrome = window.chrome || {runtime: {}};")
                    page = ctx.new_page()
                    resp = page.goto(url, wait_until="networkidle", timeout=25000)
                    html = page.content()
                    status = resp.status if resp else 0
                    ctype = (resp.headers.get("content-type", "") if resp else "") or "text/html"
                    browser.close()
            except Exception as e:
                print(json.dumps({"renderError": str(e)[:300]}, ensure_ascii=False))
                raise SystemExit(3)
            print(json.dumps({"status": status, "contentType": ctype, "body": html[:30000]}, ensure_ascii=True))
            """;

    /** 上游数据注入的序列化器（URL 以 JSON 字面量嵌入脚本，防注入）。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 宿主出口：沙盒与重放。 */
    interface Host {
        boolean sandboxEnabled();

        ProvisionerSandboxBackend backend(String scope, String uid);

        <T> T withReplay(WorkflowRunCtx ctx, Supplier<T> body);
    }

    /**
     * 渲染抓取：输出键与普通模式完全一致（status/contentType/body），下游节点无感知差异。
     */
    WorkflowEngine.NodeOut fetch(Host host, WorkflowDsl.Node n, WorkflowRunCtx ctx, URI uri, int timeoutMs) {
        if (!host.sandboxEnabled()) {
            throw new BizException("节点「" + n.getId() + "」渲染抓取依赖沙盒，请先在设置页开启「沙盒 API 与工作流节点」（tool.sandbox.enabled）");
        }
        SsrfGuard.requirePublicHost(uri);   // 沙盒内发起的请求 JVM 管不到，主 URL 必须先过校验
        String urlJson;
        try {
            urlJson = MAPPER.writeValueAsString(uri.toString());
        } catch (Exception ex) {
            throw new BizException("节点「" + n.getId() + "」渲染 URL 序列化失败：" + ex.getMessage());
        }
        String file = "/tmp/wf_render_" + n.getId() + "_" + System.currentTimeMillis() + "_"
                + UUID.randomUUID().toString().substring(0, 8) + ".py";
        // 超时：渲染含浏览器启动与 networkidle 等待，钳在 30~120s（timeoutMs 只配普通模式的 HTTP 超时）
        int timeoutSeconds = Math.max(30, Math.min(120, timeoutMs / 1000));
        ProvisionerSandboxBackend.ExecuteResponse resp = host.withReplay(ctx, () -> {
            ProvisionerSandboxBackend backend = host.backend("workflow", ctx.uid);
            backend.putFile(file, RENDER_PY.replace("__URL_JSON__", urlJson));
            return backend.execute("python3 " + file, timeoutSeconds);
        });
        String output = resp.output() == null ? "" : resp.output().trim();
        if (resp.exitCode() == null || resp.exitCode() != 0) {
            throw new BizException("节点「" + n.getId() + "」渲染抓取失败（exit=" + resp.exitCode() + "）："
                    + WorkflowRunCtx.abbreviate(output, 500));
        }
        Map<String, Object> parsed;
        try {
            parsed = MAPPER.readValue(output, Map.class);
        } catch (Exception ex) {
            throw new BizException("节点「" + n.getId() + "」渲染输出不是合法 JSON（可能被输出上限截断）："
                    + WorkflowRunCtx.abbreviate(output, 300));
        }
        int status = parsed.get("status") instanceof Number num ? num.intValue() : 0;
        String contentType = String.valueOf(parsed.getOrDefault("contentType", ""));
        String body = String.valueOf(parsed.getOrDefault("body", ""));
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("url", uri.toString());
        trace.put("render", true);
        trace.put("status", status);
        trace.put("contentType", contentType);
        trace.put("bodyChars", body.length());
        String stateBody = body.length() > HTTP_BODY_STATE_CHARS
                ? body.substring(0, HTTP_BODY_STATE_CHARS) + "…（已截断，全长 " + body.length() + " 字符）"
                : body;
        return new WorkflowEngine.NodeOut(
                Map.of("status", status, "body", stateBody, "contentType", contentType), null, null, trace);
    }

    /**
     * 前端渲染（SPA）页面壳判定（静态可测）：HTML 响应 + 体积小 + 命中「启用 JavaScript」类提示词。
     * 特征在<b>去空白后的小写</b>上匹配——中文提示通常无空格、英文提示空格不统一；
     * 刻意收紧为「提示词 + 体积」双条件，避免对引用了这类措辞的正常页面误报。
     */
    static boolean isSpaShell(String body, String contentType) {
        if (body == null || body.isEmpty() || body.length() > SPA_SHELL_MAX_CHARS){ return false; }
        if (contentType != null && !contentType.isBlank() && !contentType.toLowerCase()
            .contains("html")){ return false; }
        String flat = body.toLowerCase().replaceAll("\\s+", "");
        return flat.contains("enablejavascript")            // Please/Enable JavaScript to...
                || flat.contains("javascriptenabled")       // ...without JavaScript enabled
                || flat.contains("javascriptisdisabled")
                || flat.contains("requiresjavascript")
                || flat.contains("needjavascript")
                || flat.contains("请启用javascript")
                || flat.contains("需要启用javascript")
                || flat.contains("浏览器不支持javascript");
    }
}
