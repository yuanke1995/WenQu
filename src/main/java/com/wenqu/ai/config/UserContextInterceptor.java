package com.wenqu.ai.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.AuthService;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.Map;

/**
 * 请求入口解析当前用户身份并装载到 {@link RequestUser}（ThreadLocal）。
 * <p>
 * 身份来源两处：① {@code Authorization: Bearer <JWT>}（本地登录，含 OIDC/SAML 换来的令牌）；
 * ② {@code X-Api-Key} + 该 Key 的「代表账号」（集成方专用，见下方通道注释）。
 * 令牌失效、或用户不存在/被禁用 → 直接 401。
 * 两者都没带 → {@link RequestUser#SYSTEM}（不读任何客户端自报请求头，避免伪造身份/越权提权）。
 * <p>
 * 经令牌认证成功时在请求上打 {@link #ATTR_AUTHENTICATED} 标记，供 SecurityConfig 判断「是否已登录」。
 *
 * @author yuanke
 */
@Component
public class UserContextInterceptor implements HandlerInterceptor {

    /** 请求属性名：本次请求已通过登录令牌认证 */
    public static final String ATTR_AUTHENTICATED = "ai.authenticated";

    /** 请求属性名：本次请求通过 API Key 建立身份，且该身份是哪个账号 */
    public static final String ATTR_API_KEY_UID = "ai.apiKeyUid";

    /**
     * 用户档案 60s 进程内缓存：每个 /api/** 请求都会走 {@code selectById}（JWT 是本地校验无 IO，
     * 用户行是唯一每请求必查的数据库热点）。管理端改完档案会调 {@link #evict} 当场逐出；
     * 没有走管理端点的改动（直接改库等）最迟 60s 生效。
     * 负结果（不存在/查询异常）不缓存，瞬态故障不放大成 401。
     * 容量上界 = 登录过的不同 uid 数（过期条目惰性失效），企业规模下可忽略。
     */
    private record CachedUser(User user, long expireAt) {
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, CachedUser> USER_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long USER_CACHE_TTL_MS = 60_000;

    private final UserMapper userMapper;
    private final AuthService authService;
    private final com.wenqu.ai.service.UserRoleService userRoleService;
    private final com.wenqu.ai.service.ApiKeyService apiKeyService;
    private final com.wenqu.ai.service.ServiceAccountService serviceAccountService;
    private final com.wenqu.ai.service.OnlinePresenceService presenceService;
    private final ObjectMapper objectMapper;

    public UserContextInterceptor(UserMapper userMapper, AuthService authService,
                                  com.wenqu.ai.service.UserRoleService userRoleService,
                                  com.wenqu.ai.service.ApiKeyService apiKeyService,
                                  com.wenqu.ai.service.ServiceAccountService serviceAccountService,
                                  com.wenqu.ai.service.OnlinePresenceService presenceService,
                                  ObjectMapper objectMapper) {
        this.userMapper = userMapper;
        this.authService = authService;
        this.userRoleService = userRoleService;
        this.apiKeyService = apiKeyService;
        this.serviceAccountService = serviceAccountService;
        this.presenceService = presenceService;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // 先清上一请求可能遗留的身份（preHandle 返回 false 时 afterCompletion 不一定执行，线程池会复用线程）
        RequestUser.clear();
        com.wenqu.ai.util.TenantContext.clear();
        // SCIM 2.0 入站（机器凭据）：Authorization 是认证源专属 Bearer 而非用户 JWT，
        // 这里不做解析/不设登录态，整条链对它豁免——鉴权由 ScimService.authenticate 强校验
        String scimPath = request.getRequestURI().substring(request.getContextPath().length());
        if (scimPath.startsWith("/api/ai/scim/")) {
            RequestUser.set(RequestUser.SYSTEM, null, List.of());
            return true;
        }
        // 本机执行器通道：Authorization 是设备令牌（非用户 JWT），身份由控制器用令牌哈希自证。
        // 不在这里解析，否则任何合法设备令牌都会因为"不是 JWT"被判成登录失效。
        if (scimPath.equals("/api/ai/executor/poll") || scimPath.equals("/api/ai/executor/result")
                || scimPath.equals("/api/ai/executor/heartbeat") || scimPath.equals("/api/ai/executor/ack")) {
            RequestUser.set(RequestUser.SYSTEM, null, List.of());
            return true;
        }
        String token = bearerToken(request);
        // OpenAI SDK 默认鉴权头 Bearer sk-… 与 X-Api-Key 是同一把凭据：跳过 JWT 解析，
        // 落到下面 Key 装载分支统一处理（同一身份、同一 scope、同一硬边界），不在两处各认一套。
        if (token != null && !token.startsWith("sk-")) {
            Map<String, Object> claims = authService.claimsFromToken(token);
            if (claims == null){ return reject(response, "登录状态已失效，请重新登录"); }
            String uid = String.valueOf(claims.get("sub"));
            if (uid == null || uid.isBlank() || "null".equals(uid)){ return reject(response, "登录状态已失效，请重新登录"); }
            User u = safeLoad(uid);
            if (u == null || (u.getStatus() != null && u.getStatus() == 0)) {
                return reject(response, "账号不存在或已被禁用");
            }
            // 会话治理：令牌 ep 与用户当前会话代数不符即失效——改密/管理员强制下线后，旧令牌（含其他
            // 设备与被盗会话）当场作废。没有 ep 声明同样拒：本类只签发带 ep 的令牌，缺声明即非法形态。
            long want = u.getTokenEpoch() == null ? 0L : u.getTokenEpoch();
            Object ep = claims.get("ep");
            if (!(ep instanceof Number n) || n.longValue() != want) {
                return reject(response, "登录状态已失效（账号安全状态已变更或被强制下线），请重新登录");
            }
            // 在线口径与令牌有效期同一条：最近一次请求距今超过 24 小时即失效（滑动窗口），
            // 请求不断就一直有效。Redis 故障时 touch 放行，不把缓存故障放大成全员掉线。
            long iat = claims.get("iat") instanceof Number t ? t.longValue() : 0L;
            String tenantId = u.getTenantId() == null || u.getTenantId().isBlank()
                    ? com.wenqu.ai.util.TenantContext.DEFAULT_TENANT : u.getTenantId();
            if (!presenceService.touch(tenantId, u.getUid(),
                    com.wenqu.ai.service.OnlinePresenceService.sessionId(claims, token), iat)) {
                return reject(response, "登录已超过 24 小时未使用，请重新登录");
            }
            request.setAttribute(ATTR_AUTHENTICATED, Boolean.TRUE);
            // 多角色装载（并集判定口径）：鉴权一律用 roles()，role() 仅展示
            RequestUser.set(u.getUid(), u.getDepartmentId(), userRoleService.rolesOf(u.getUid()));
            // 租户绑定：与身份同处装载，行级过滤由 WenquTenantLineHandler 拼在 SQL 上。
            // 空归属按 default 处理（存量行加列时由数据库默认值回填，不该出现空，出现也不能变成「看全部」）
            com.wenqu.ai.util.TenantContext.bind(
                    u.getTenantId() == null || u.getTenantId().isBlank()
                            ? com.wenqu.ai.util.TenantContext.DEFAULT_TENANT : u.getTenantId());
            return true;
        }
        // 无令牌：先看是不是服务账号通道（非人类身份），再看 API Key，都不是才落 SYSTEM。
        // 服务账号的判定口径与人类用户完全一致（角色绑在 c_ai_user_role，uid=svc:{id}）——
        // 差异只在「凭据是长期机器令牌、不在 c_ai_user 表、不能登录网页」。
        String svcToken = request.getHeader("X-Service-Token");
        if (svcToken != null && !svcToken.isBlank() && com.wenqu.ai.service.ServiceAccountService.isServiceToken(svcToken)) {
            com.wenqu.ai.model.ServiceAccount acc = serviceAccountService.verify(svcToken);
            if (acc == null){ return reject(response, "服务账号令牌无效、已停用或已过期"); }
            String svcUid = com.wenqu.ai.service.ServiceAccountService.uidOf(acc);
            request.setAttribute(ATTR_AUTHENTICATED, Boolean.TRUE);
            // 先装载归属租户，再取角色。两处都不能省：
            // ① 租户取建号时记下的那一个，不写死 default——角色定义快照按租户键控，
            //    绑错租户的症状是「角色行查得到、但该租户的角色表里没这条定义」，
            //    于是判定静默按停用角色处理，调用方只拿到一句 403，看不出问题在哪；
            // ② 顺序反了则角色查询跑在无租户上下文里（谓词不注入），读到的是跨租户全集。
            com.wenqu.ai.util.TenantContext.bind(acc.getTenantId() == null || acc.getTenantId().isBlank()
                    ? com.wenqu.ai.util.TenantContext.DEFAULT_TENANT : acc.getTenantId());
            RequestUser.set(svcUid, null, userRoleService.rolesOf(svcUid));
            return true;
        }
        // 无令牌：先看是不是 API Key 通道（集成方专用），也不是才落 SYSTEM。
        //
        // 这条通道等价于「长期免密的某个账号」，所以边界写在两处：① 必须有显式代表账号
        // （不靠 created_by 推断——签发人往往是管理员，让第三方拿着 Key 变成管理员是反的）；
        // ② 能碰哪些端点由 SecurityConfig 那一侧收窄（账号自服务与能力配置面不从 Key 走）。
        // 身份装在这里、端点判定装在那里，是因为下游一切按 RequestUser 走：会话归属、沙盒工作区、
        // 个人 MCP 与技能、长期记忆、产物归属、模型默认值、租户行级过滤、限流分池全都要一个真 uid，
        // 少装这一步这些能力不是报错，是静默落到 SYSTEM 上（与那几条「弹性线程丢身份」同一个形状）。
        String plainKey = apiKeyFromHeaders(request);
        if (plainKey != null && !plainKey.isBlank()) {
            com.wenqu.ai.model.ApiKey rec = apiKeyService.verify(plainKey);
            if (rec != null) {
                String actAs = rec.getActAsUid();
                if (actAs == null || actAs.isBlank()) {
                    return reject(response, "该 API Key 未设「代表账号」，不能用于问答链路：在 API Key 管理里指定一个专用账号");
                }
                User u = safeLoad(actAs);
                if (u == null || (u.getStatus() != null && u.getStatus() == 0)) {
                    return reject(response, "该 API Key 的代表账号不存在或已被禁用：" + actAs);
                }
                request.setAttribute(ATTR_AUTHENTICATED, Boolean.TRUE);
                request.setAttribute(ATTR_API_KEY_UID, u.getUid());
                RequestUser.set(u.getUid(), u.getDepartmentId(), userRoleService.rolesOf(u.getUid()));
                com.wenqu.ai.util.TenantContext.bind(
                        u.getTenantId() == null || u.getTenantId().isBlank()
                                ? com.wenqu.ai.util.TenantContext.DEFAULT_TENANT : u.getTenantId());
                return true;
            }
            // Bearer 形态的 Key 无效就是明确的 401，不落到 SYSTEM 再让登录门禁给一句「请先登录」
            if (rec == null && isBearerApiKey(request)) {
                return reject(response, "API Key 无效、已停用或已过期");
            }
        }
        // 没有真实身份（公开端点 / 登录引导）。SYSTEM 不是可登录账号，roles 为空，不能借它拿权限。
        RequestUser.set(RequestUser.SYSTEM, null, List.of());
        // SYSTEM 不绑租户：分享/开放端点在各自的入口处按归属人绑定（访客看到的是发布者租户里的资源，
        // 不是「无租户」）；这里保持未绑定，让系统线程与公开端点走同一套不过滤语义
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        RequestUser.clear();
        com.wenqu.ai.util.TenantContext.clear();
    }

    /**
     * 成员档案变更后逐出这条缓存（改归属/禁用/改角色）。
     * <p>TTL 内的延迟对多数管理动作只是「慢一分钟」，对归属不是：旧租户的口径多留 60 秒，
     * 就是 60 秒的跨租户读写——被挪走的人还能看见原租户的成员名单。所以改完当场逐出。
     */
    public static void evict(String uid) {
        if (uid != null && !uid.isBlank()){ USER_CACHE.remove(uid); }
    }

    private User safeLoad(String uid) {
        if (uid == null || uid.isBlank()){ return null; }
        CachedUser cached = USER_CACHE.get(uid);
        if (cached != null && cached.expireAt() > System.currentTimeMillis()) {
            return cached.user();
        }
        try {
            User u = userMapper.selectById(uid);
            if (u != null) {
                USER_CACHE.put(uid, new CachedUser(u, System.currentTimeMillis() + USER_CACHE_TTL_MS));
            }
            return u;
        } catch (Exception ignored) {
            // 用户表未就绪/查询异常都不应阻断请求：降级为 SYSTEM 可见范围
            return null;
        }
    }

    /** 凭据取值：X-Api-Key 优先；OpenAI SDK 默认的 Bearer sk-… 等价为同一把 Key */
    private static String apiKeyFromHeaders(HttpServletRequest request) {
        String k = request.getHeader("X-Api-Key");
        if (k != null && !k.isBlank()){ return k.trim(); }
        String bearer = bearerToken(request);
        return bearer != null && bearer.startsWith("sk-") ? bearer : null;
    }

    private static boolean isBearerApiKey(HttpServletRequest request) {
        String h = request.getHeader("Authorization");
        return h != null && h.regionMatches(true, 0, "Bearer sk-", 0, 10);
    }

    private static String bearerToken(HttpServletRequest request) {
        String h = request.getHeader("Authorization");
        if (h == null || !h.regionMatches(true, 0, "Bearer ", 0, 7)){ return null; }
        String t = h.substring(7).trim();
        return t.isEmpty() ? null : t;
    }

    /**
     * 401 出口：v1 命名空间必须回 OpenAI 形状的错误体。
     * <p>身份解析比访问控制更早，这里过去固定写平台包络，导致「Key 无效 / 代表账号异常」这类
     * 接入期最常见的 401 在 v1 端点上形状与契约不符——SDK 按 {error:{...}} 解析会读空。
     * 判据与 SecurityConfig.accessErrorJson、GlobalExceptionHandler.error 同源（路径前缀），
     * 并在 v1 文案里补上「去哪签 Key、怎么自检」，让集成方不用翻文档就能自己修。</p>
     */
    private boolean reject(HttpServletResponse response, String msg) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        HttpServletRequest req = attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra
                ? sra.getRequest() : null;
        String path = req == null ? "" : req.getRequestURI().substring(req.getContextPath().length());
        if (!path.startsWith(com.wenqu.ai.openapi.OpenApiRegistry.PREFIX)) {
            response.getWriter().write(objectMapper.writeValueAsString(ResultJson.error(401, msg)));
            return false;
        }
        Map<String, Object> err = new java.util.LinkedHashMap<>();
        err.put("message", msg + "；v1 端点需 X-Api-Key 或 Authorization: Bearer sk-…，"
                + "可在「个人设置 → API 密钥」签发，并用 GET "
                + com.wenqu.ai.openapi.OpenApiRegistry.PREFIX + "me 自检");
        err.put("type", "authentication_error");
        err.put("code", "authentication_error");
        String rid = com.wenqu.ai.openapi.RequestIdFilter.current();
        err.put("request_id", rid == null ? "" : rid);
        response.getWriter().write(objectMapper.writeValueAsString(Map.of("error", err)));
        return false;
    }
}
