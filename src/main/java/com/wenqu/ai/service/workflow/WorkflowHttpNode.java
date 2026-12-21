package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * http 节点执行（从 {@link WorkflowEngine} 抽出）：普通 HTTP 抓取 + SPA 渲染抓取 + 凭据注入脱敏。
 *
 * <p>三条安全边界都在这里，改任何一条都要同时看另外两条：
 * <ul>
 *   <li><b>SSRF 逐跳校验</b>：重定向手动跟进、每跳重新过 {@link SsrfGuard}（自动跟随会绕过单次校验）；</li>
 *   <li><b>凭据明文不出 trace</b>：{@code {{credential:名称}}} 只在本对象内解成明文，进 state 前先脱敏——
 *       回显型服务（httpbin /get 之类）会把请求头写回响应体，不脱敏则明文经 body 全链路可见；</li>
 *   <li><b>SPA 壳 fail-loud</b>：抓到「启用 JavaScript」空壳就报错指明能力边界，不把壳文本喂给下游 LLM。</li>
 * </ul>
 *
 * <p>拆出来的理由：这是「出站 HTTP」一族，与图编译/节点包装无关；放在 1600 行引擎里时，
 * 改一条脱敏规则要在执行内核中翻找。
 */
@Slf4j
final class WorkflowHttpNode {

    private static final int HTTP_BODY_STATE_CHARS = 20_000;         // 进 state 的正文截断（trace 同）
    /** 凭据引用语法（与 WorkflowEngine.VAR_REF 的 node.key 形态刻意区分：冒号非点）。 */
    private static final java.util.regex.Pattern CRED_REF =
            java.util.regex.Pattern.compile("\\{\\{\\s*credential\\s*:\\s*([^{}]+?)\\s*\\}\\}");

    /** 上游数据注入的序列化器（URL 以 JSON 字面量嵌入脚本，防注入）。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 宿主出口：沙盒、配置、重放与 trace 结果装配（都在 WorkflowEngine 上）。 */
    interface Host {
        boolean sandboxEnabled();

        ProvisionerSandboxBackend backend(String scope, String uid);

        /** 节点体内的身份与配置重放。 */
        <T> T withReplay(WorkflowRunCtx ctx, Supplier<T> body);

        /** 渲染引用（{{node.key}}）。 */
        Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state);

        /** 凭据明文按归属人取（名称 → 明文）。 */
        Map<String, String> credentialPlain(String uid);

        WorkflowEngine.NodeOut nodeOut(Map<String, Object> output, Object trace);
    }

    /**
     * HTTP 请求节点：方法/URL/头/体 + 超时；SSRF 逐跳内联校验（fail-loud）。
     * 输出 status / body（进 state 截断 2 万字符）/ contentType。
     */
    private final WorkflowSpaRenderer spaRenderer = new WorkflowSpaRenderer();

    private final WorkflowHttpFetcher fetcher = new WorkflowHttpFetcher();

    /** 渲染器出口：沙盒与重放复用本类的宿主。 */
    private static final class SpaHostAdapter implements WorkflowSpaRenderer.Host {
        private final Host host;

        SpaHostAdapter(Host host) {
            this.host = host;
        }

        @Override
        public boolean sandboxEnabled() {
            return host.sandboxEnabled();
        }

        @Override
        public ProvisionerSandboxBackend backend(String scope, String uid) {
            return host.backend(scope, uid);
        }

        @Override
        public <T> T withReplay(WorkflowRunCtx ctx, Supplier<T> body) {
            return host.withReplay(ctx, body);
        }
    }

    Function<OverAllState, WorkflowEngine.NodeOut> body(Host host, WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            Secrets secrets = new Secrets(host, ctx);   // 本次执行的凭据解析器（明文只活在这里）
            String method = methodOf(n);
            // URL/请求头/请求体三处都支持 {{credential:名称}}：解析成明文出站，模板本身留在 DSL 里
            String url = secrets.resolve(render(host, WorkflowNodeConfig.cfgStr(n, "url", true), ctx, state),
                    n.getId());
            URI uri;
            try {
                uri = URI.create(url.trim());
            } catch (Exception e) {
                throw new BizException("节点「" + n.getId() + "」URL 不合法：" + secrets.redact(url));
            }
            int timeoutMs = WorkflowNodeConfig.cfgInt(n, "timeoutMs", 15_000, 1_000, 60_000);
            // 渲染抓取模式（SPA）：不走 Java HttpClient，改在沙盒里用 Playwright 无头浏览器执行 JS 后取 DOM
            if (WorkflowNodeConfig.cfgBool(n, "render", false)) {
                return spaRenderer.fetch(new SpaHostAdapter(host), n, ctx, uri, timeoutMs);
            }
            Map<String, String> headers = headersOf(host, n, ctx, state, secrets);
            String reqBody = "GET".equals(method) ? null
                    : secrets.resolve(render(host, WorkflowNodeConfig.cfgStr(n, "body", false), ctx, state), n.getId());
            WorkflowHttpFetcher.Result r = fetcher.fetch(new WorkflowHttpFetcher.FetchReq(
                    n.getId(), uri, method, headers, reqBody, timeoutMs, secrets::redact));
            return nodeOut(n, r, secrets);
        };
    }

    /** 方法归一：缺省 GET；只放行四种（其余静默变成 GET 会让用户以为发了别的语义）。 */
    private static String methodOf(WorkflowDsl.Node n) {
        String method = WorkflowNodeConfig.cfgStr(n, "method", false).toUpperCase(Locale.ROOT);
        if (method.isEmpty()){ return "GET"; }
        if (!List.of("GET", "POST", "PUT", "DELETE").contains(method)) {
            throw new BizException("节点「" + n.getId() + "」不支持的 HTTP 方法：" + method);
        }
        return method;
    }

    /** 请求头：支持 {k:v} 对象与 [{key,value}] 列表两种形态（画布两种编辑形态都存过）。 */
    private static Map<String, String> headersOf(Host host, WorkflowDsl.Node n, WorkflowRunCtx ctx,
                                                 OverAllState state, Secrets secrets) {
        Map<String, String> headers = new LinkedHashMap<>();
        Object hCfg = n.getConfig() == null ? null : n.getConfig().get("headers");
        if (hCfg instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getKey() == null){ continue; }
                headers.put(String.valueOf(e.getKey()), secrets.resolve(render(host,
                        String.valueOf(e.getValue() == null ? "" : e.getValue()), ctx, state), n.getId()));
            }
        } else if (hCfg instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && m.get("key") != null) {
                    headers.put(String.valueOf(m.get("key")), secrets.resolve(render(host,
                            String.valueOf(m.get("value") == null ? "" : m.get("value")), ctx, state), n.getId()));
                }
            }
        }
        return headers;
    }

    /** 输出装配：SPA 壳 fail-loud + trace 脱敏 + body 截断与脱敏。 */
    private static WorkflowEngine.NodeOut nodeOut(WorkflowDsl.Node n, WorkflowHttpFetcher.Result r, Secrets secrets) {
        if (r.body().isEmpty() && r.status() >= 300 && r.status() < 400) {
            throw new BizException("节点「" + n.getId() + "」重定向未产生最终响应（HTTP " + r.status() + "）");
        }
        // SPA 壳检测：前端渲染页面的 HTTP 原始响应只有挂载点空壳 + 「启用 JavaScript」提示，
        // 正文要等浏览器执行 JS 后由接口拉取——纯 HTTP 抓取永远拿不到。抓到壳就 fail-loud 指明
        // 能力边界，不把壳文本喂给下游 LLM 产出「无法总结」式回答。
        if (isSpaShell(r.body(), r.contentType())) {
            throw new BizException("节点「" + n.getId() + "」抓到的是前端渲染（SPA）页面壳，正文需浏览器执行 JavaScript 才存在，"
                    + "HTTP 抓取拿不到。可在节点配置开启「渲染抓取（SPA 页面）」改走沙盒无头浏览器执行 JS，"
                    + "或改用服务端渲染的数据源");
        }
        Map<String, Object> trace = new LinkedHashMap<>();
        // trace 里的 URL 也脱敏：用户可能把凭据放在 query 上（如 ?key={{credential:xx}}）
        trace.put("status", r.status());
        trace.put("contentType", r.contentType());
        trace.put("bodyChars", r.body().length());
        // 响应体同样要脱敏：出站请求头解的是明文，而回显型服务
        // （httpbin /get、各类调试代理）会把收到的请求头原样写回响应体——不脱敏则凭据明文
        // 经 body 进 state → end 节点 outputs → 前端/run 记录/trace 全链路可见，
        // 违反「凭据明文不出现在任何 trace/日志/前端返回」的验收口径。
        String stateBody = r.body().length() > HTTP_BODY_STATE_CHARS
                ? r.body().substring(0, HTTP_BODY_STATE_CHARS) + "…（已截断，全长 " + r.body().length() + " 字符）"
                : r.body();
        Map<String, Object> output = Map.of("status", r.status(), "body", secrets.redact(stateBody),
                "contentType", r.contentType());
        return new WorkflowEngine.NodeOut(output, null, null, trace);
    }

    /** SPA 壳判定（静态可测，语义见 {@link WorkflowSpaRenderer#isSpaShell}）。 */
    static boolean isSpaShell(String body, String contentType) {
        return WorkflowSpaRenderer.isSpaShell(body, contentType);
    }

    private static String render(Host host, String template, WorkflowRunCtx ctx, OverAllState state) {
        return WorkflowEngine.render(template, ref -> host.resolveRef(ref, ctx, state));
    }

    /**
     * 单次 http 节点执行的凭据解析器：把 {@code {{credential:名称}}} 换成明文，
     * 并记住本次用到的明文，用于 trace 与报错的脱敏出口。
     * <p>
     * 明文只活在这个对象里（节点执行结束即可回收），不写入 state、不进 trace、不打日志；
     * 名称未配置 → fail-loud（不静默留空，否则会把残缺的 URL/请求头发出去）。
     */
    private static final class Secrets {
        private final Host host;
        private final WorkflowRunCtx ctx;
        /** 本次用到的明文（脱敏用；去重） */
        private final List<String> values = new java.util.ArrayList<>();
        /** 该用户凭据明文（名称 → 明文），首次用到时查一次库 */
        private Map<String, String> cache;

        Secrets(Host host, WorkflowRunCtx ctx) {
            this.host = host;
            this.ctx = ctx;
        }

        private String plain(String name) {
            if (cache == null) {
                cache = host.withReplay(ctx, () -> host.credentialPlain(ctx.uid));
            }
            return cache.get(name);
        }

        /** 把 {{credential:名称}} 替换为明文（按归属人取；未配置 → fail-loud） */
        String resolve(String template, String nodeId) {
            if (template == null || template.isEmpty()){ return template; }
            java.util.regex.Matcher m = CRED_REF.matcher(template);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String name = m.group(1).trim();
                String plain = plain(name);
                if (plain == null) {
                    throw new BizException("节点「" + nodeId + "」引用了未配置的凭据「" + name
                            + "」：请先在画布的「凭据」里添加（值加密保存，不会写进 DSL）");
                }
                if (!plain.isEmpty() && !values.contains(plain)){ values.add(plain); }
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(plain));
            }
            m.appendTail(sb);
            return sb.toString();
        }

        /** 脱敏：把本次用到的明文替换为 ****（trace 与报错出口专用） */
        String redact(String s) {
            if (s == null || values.isEmpty()){ return s; }
            String out = s;
            for (String v : values){ out = out.replace(v, "****"); }
            return out;
        }
    }
}
