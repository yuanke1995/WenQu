package com.wenqu.ai.openapi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.condition.PathPatternsRequestCondition;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import com.wenqu.ai.vo.protocol.OpenApiInfoVo;
import com.wenqu.ai.vo.protocol.OpenApiMediaTypeVo;
import com.wenqu.ai.vo.protocol.OpenApiOperationVo;
import com.wenqu.ai.vo.protocol.OpenApiParamVo;
import com.wenqu.ai.vo.protocol.OpenApiRequestBodyVo;
import com.wenqu.ai.vo.protocol.OpenApiResponseVo;
import com.wenqu.ai.vo.protocol.OpenApiServerVo;
import com.wenqu.ai.vo.protocol.OpenApiSpecVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 开放契约注册表：{@code /api/ai/v1/**} 的唯一真源。
 *
 * <p>启动期扫描 Spring 的 handler mapping，把带 {@link OpenApi} 的方法收集成条目。
 * 鉴权边界（SecurityConfig）、CORS 允许方法、scope 名册、OpenAPI 文档全部从这里派生，
 * 不再各自维护一份端点清单。</p>
 *
 * <p><b>启动期 fail-loud</b>：v1 命名空间里出现未标注的路由、重复的 method+path、
 * 非法 scope、或名单里有从未被任何端点使用的 scope，直接启动失败。这样「新增 v1 端点」
 * 必须显式声明它对集成方的可见性，不可能悄悄自动对 API Key 开放。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OpenApiRegistry {

    public static final String PREFIX = "/api/ai/v1/";

    private final ApplicationContext context;
    private final AntPathMatcher matcher = new AntPathMatcher();
    private volatile List<Endpoint> endpoints = List.of();

    /** 一条开放契约：路径是 Spring 路由模板（含 {id}），method 为大写 HTTP 方法 */
    public record Endpoint(String path, String method, String scope, String summary,
                           boolean keyAccessible, String operationId) {
    }

    private volatile boolean initialized;

    /** 上下文刷新完成后扫描：此时 Spring MVC 的 handler mapping 已经装配完毕 */
    @EventListener(ContextRefreshedEvent.class)
    public void onContextRefreshed() {
        if (initialized){ return; }
        initialized = true;
        // 按名称取：actuator 在场时容器里还有第二个同类型 bean（controllerEndpointHandlerMapping），
        // 按类型取会 NoUniqueBeanDefinitionException 直接炸启动（实机启动抓到的，MockMvc 测试不启全上下文抓不到）
        RequestMappingHandlerMapping mapping = context.getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class);
        ScanState scan = new ScanState(new ArrayList<>(), new ArrayList<>(), new LinkedHashSet<>());
        collectHandlers(mapping, scan);
        if (!scan.unannotated().isEmpty()) {
            throw new IllegalStateException("[OPENAPI] v1 命名空间存在未标注 @OpenApi 的路由，"
                    + "默认拒绝对集成方开放，请显式声明：" + scan.unannotated());
        }
        validateScopesUsed(scan.found());
        // 具体路径优先（段数多、字面量多的排前面），避免模板互相抢匹配
        scan.found().sort(Comparator.comparingInt((Endpoint ep) -> ep.path().length()).reversed());
        this.endpoints = List.copyOf(scan.found());
        log.info("[OPENAPI] 开放契约登记完成：{} 个端点，scope {}", scan.found().size(), scopes());
    }

    private record ScanState(List<Endpoint> found, List<String> unannotated,
                             Set<String> routeKeys) {}

    private static void collectHandlers(RequestMappingHandlerMapping mapping, ScanState scan) {
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e
                : mapping.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = e.getKey();
            HandlerMethod handler = e.getValue();
            Set<String> paths = patternsOf(info);
            if (paths.isEmpty()){ continue; }
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            OpenApi ann = handler.getMethodAnnotation(OpenApi.class);
            for (String p : paths) {
                if (!p.startsWith(PREFIX)){ continue; }
                collectPath(p, ann, methods, scan);
            }
        }
    }

    private static void collectPath(String path, OpenApi ann, Set<RequestMethod> methods,
                                    ScanState scan) {
        if (ann == null) {
            scan.unannotated().add(path);
            return;
        }
        if (methods.isEmpty()) {
            throw new IllegalStateException("[OPENAPI] " + path + " 未限定 HTTP 方法，无法登记契约");
        }
        String scope = validateScope(path, ann);
        for (RequestMethod m : methods) {
            String key = m.name() + " " + path;
            if (!scan.routeKeys().add(key)) {
                throw new IllegalStateException("[OPENAPI] 路由重复登记：" + key);
            }
            scan.found().add(new Endpoint(path, m.name(), scope, ann.summary(), ann.keyAccessible(),
                    operationId(m.name(), path)));
        }
    }

    private static String validateScope(String path, OpenApi ann) {
        String scope = ann.scope();
        // scope 留空 + keyAccessible=true = 任意有效 Key 可读（契约文档这类无需能力授权的面）
        if (!scope.isBlank() && !OpenApiScopes.ALL.contains(scope)) {
            throw new IllegalStateException("[OPENAPI] " + path + " 的 scope 非法：" + scope);
        }
        if (!ann.keyAccessible() && !scope.isBlank()) {
            throw new IllegalStateException("[OPENAPI] " + path + " 不对 Key 开放却声明了 scope：" + scope);
        }
        return scope;
    }

    private static void validateScopesUsed(List<Endpoint> found) {
        // 名单对账：每个 scope 都必须真有端点在用，避免签发页出现勾了也没用的选项
        for (String s : OpenApiScopes.ALL) {
            if (found.stream().noneMatch(ep -> ep.keyAccessible() && s.equals(ep.scope()))) {
                throw new IllegalStateException("[OPENAPI] scope 「" + s + "」没有任何开放端点使用，请核对名单");
            }
        }
    }

    private static Set<String> patternsOf(RequestMappingInfo info) {
        PathPatternsRequestCondition pp = info.getPathPatternsCondition();
        if (pp != null && !pp.getPatternValues().isEmpty()){ return pp.getPatternValues(); }
        // 兼容 ant_path_matcher 策略（Boot 3 默认 PathPatternParser，此分支只是兜住显式切换的部署）
        var legacy = info.getPatternsCondition();
        return legacy == null ? Set.of() : legacy.getPatterns();
    }

    private static String operationId(String method, String path) {
        StringBuilder sb = new StringBuilder(method.toLowerCase());
        for (String seg : path.substring(PREFIX.length()).split("/")) {
            if (seg.isBlank()){ continue; }
            if (seg.startsWith("{") && seg.endsWith("}")) {
                sb.append("By").append(cap(seg.substring(1, seg.length() - 1)));
            } else {
                sb.append(cap(seg.replace('-', '_')));
            }
        }
        return sb.toString();
    }

    private static String cap(String s) {
        if (s.isBlank()){ return ""; }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** 当前登记的开放端点（不可变） */
    public List<Endpoint> all() {
        return endpoints;
    }

    /** Key 通道的放行判定：只有标注了 keyAccessible 的 method+path 才可达，其余默认拒绝 */
    public Optional<Endpoint> match(String method, String path) {
        if (method == null || path == null || !path.startsWith(PREFIX)){ return Optional.empty(); }
        return endpoints.stream()
                .filter(ep -> ep.keyAccessible() && ep.method().equalsIgnoreCase(method)
                        && matcher.match(ep.path(), path))
                .findFirst();
    }

    /** 某条路径上登记的 HTTP 方法（CORS 预检据此回 Allow-Methods，GET 端点不再被漏掉） */
    public Set<String> methodsFor(String path) {
        Set<String> out = new LinkedHashSet<>();
        if (path == null){ return out; }
        for (Endpoint ep : endpoints) {
            if (matcher.match(ep.path(), path)){ out.add(ep.method()); }
        }
        return out;
    }

    /** 实际被端点使用的 scope 名册 */
    public List<String> scopes() {
        return OpenApiScopes.ALL.stream()
                .filter(s -> endpoints.stream().anyMatch(ep -> ep.keyAccessible() && s.equals(ep.scope())))
                .toList();
    }

    /** 每个 scope 覆盖哪些端点（签发页「这个勾选项能调什么」的可核对数据源） */
    public Map<String, List<String>> scopeEndpoints() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String s : OpenApiScopes.ALL) {
            out.put(s, endpoints.stream()
                    .filter(ep -> ep.keyAccessible() && s.equals(ep.scope()))
                    .map(ep -> ep.method() + " " + ep.path())
                    .toList());
        }
        return out;
    }

    /** 生成 OpenAPI 3.1 文档（只含 v1，字段不编造：请求体 schema 未声明即不写死） */
    public OpenApiSpecVo spec(String contextPath) {
        OpenApiInfoVo info = new OpenApiInfoVo("问渠开放 API", "1.0.0",
                "由服务端开放契约注册表实时生成；路径、方法、scope 与鉴权判定同源");
        List<OpenApiServerVo> servers = List.of(new OpenApiServerVo(contextPath == null ? "" : contextPath));
        List<Map<String, List<String>>> security = List.of(Map.of("ApiKeyAuth", List.of()),
                Map.of("BearerKey", List.of()));

        Map<String, Map<String, OpenApiOperationVo>> paths = new LinkedHashMap<>();
        for (Endpoint ep : endpoints) {
            Map<String, OpenApiOperationVo> item = paths.computeIfAbsent(ep.path(), k -> new LinkedHashMap<>());
            OpenApiOperationVo op = operationOf(ep);
            item.put(ep.method().toLowerCase(), op);
        }
        Map<String, Object> components = components();
        return new OpenApiSpecVo("3.1.0", info, servers, security, paths, components);
    }

    private static Map<String, Object> components() {
        Map<String, Object> schemes = new LinkedHashMap<>();
        schemes.put("ApiKeyAuth", Map.of("type", "apiKey", "in", "header", "name", "X-Api-Key"));
        schemes.put("BearerKey", Map.of("type", "http", "scheme", "bearer",
                "description", "Bearer sk-…（OpenAI SDK 默认鉴权头）"));
        Map<String, Object> errorProps = new LinkedHashMap<>();
        errorProps.put("message", Map.of("type", "string"));
        errorProps.put("type", Map.of("type", "string"));
        errorProps.put("code", Map.of("type", "string"));
        errorProps.put("request_id", Map.of("type", "string"));
        Map<String, Object> errorSchema = Map.of("type", "object", "properties", errorProps);
        Map<String, Object> schemas = new LinkedHashMap<>();
        schemas.put("Error", Map.of("type", "object", "properties", Map.of("error", errorSchema)));
        Map<String, Object> components = new LinkedHashMap<>();
        components.put("securitySchemes", schemes);
        components.put("schemas", schemas);
        return components;
    }

    private static OpenApiOperationVo operationOf(Endpoint ep) {
        List<Map<String, List<String>>> opSecurity = null;
        String description;
        if (!ep.keyAccessible()) {
            opSecurity = List.of();
            description = "不走 API Key 通道（令牌即凭据的入站 webhook）";
        } else {
            description = ep.scope().isBlank()
                    ? "任意有效 API Key 可读（无需额外 scope）"
                    : "API Key 需开通 scope: " + ep.scope();
        }
        List<OpenApiParamVo> params = pathParams(ep.path());
        OpenApiRequestBodyVo requestBody = "GET".equals(ep.method()) ? null
                : new OpenApiRequestBodyVo(true, Map.of("application/json",
                        new OpenApiMediaTypeVo(Map.of("type", "object"))));
        Map<String, OpenApiResponseVo> responses = new LinkedHashMap<>();
        responses.put("200", new OpenApiResponseVo("成功", null));
        responses.put("default", new OpenApiResponseVo("错误",
                Map.of("application/json", new OpenApiMediaTypeVo(
                        Map.of("$ref", "#/components/schemas/Error")))));
        return new OpenApiOperationVo(ep.operationId(), ep.summary(), opSecurity, description,
                params.isEmpty() ? null : params, requestBody, responses);
    }

    private static final Pattern PATH_VAR = Pattern.compile("\\{([A-Za-z0-9_]+)}");

    private static List<OpenApiParamVo> pathParams(String path) {
        List<OpenApiParamVo> out = new ArrayList<>();
        Matcher m = PATH_VAR.matcher(path);
        while (m.find()) {
            out.add(new OpenApiParamVo(m.group(1), "path", true, Map.of("type", "string")));
        }
        return out;
    }
}
