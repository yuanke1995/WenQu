package com.wenqu.ai.startup;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.condition.PatternsRequestCondition;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import com.wenqu.ai.mapper.ApiEndpointMapper;
import com.wenqu.ai.mapper.MenuApiMapper;
import com.wenqu.ai.mapper.MenuMapper;
import com.wenqu.ai.mapper.PermissionCatalogMapper;
import com.wenqu.ai.model.ApiEndpoint;
import com.wenqu.ai.model.Menu;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.org.RoleService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.extern.slf4j.Slf4j;

/**
 * 启动期接口扫描：把 Spring MVC 端点自动登记进 c_ai_api（RBAC 鉴权数据源）。
 * <p>
 * 动机：接口权限要「真拦截」，前提是接口清单真实完整——手填 30+ 端点既繁琐又必然漂移。
 * 扫描 {@link RequestMappingHandlerMapping} 的全部 HandlerMethod：
 * <ul>
 *   <li>仅登记 {@code /api/} 前缀的端点（拦截器 guarded 工作区）；</li>
 *   <li>幂等：按 (method, path) 唯一键 {@code INSERT IGNORE}，新端点自动出现、已登记的不动
 *       （保留管理员改过的名称/模块）；</li>
 *   <li>名称优先取 {@code @Operation#summary}（Swagger 注解），缺失回落「Controller#方法」；</li>
 *   <li>模块取 Controller 类名（去 Controller 后缀）并按 {@link #MODULE_ZH} 对照汉化，
 *       未收录回落英文键；管理员可后续手工归类；</li>
 *   <li>菜单归属：按 Controller 对照表（{@link #DEFAULT_MENUS}）写入默认归属（多归属，供权限页分组与勾选联动）；
 *       新登记接口自动归属；零归属的内置接口启动时幂等补齐（已有任一归属则不动，尊重管理员调整）。
 *       归属不参与鉴权，管理员可在权限页任意调整。</li>
 * </ul>
 * 登记完成后 {@link RoleService#invalidateEndpointCache()} 失效鉴权缓存。
 * 扫描失败仅告警不阻塞启动（fail-safe：鉴权按库内既有数据执行）。
 * <p>@Order(10)：晚于 RbacSeedRunner（角色/菜单先就位，默认菜单归属才有可挂的 id）。
 *
 * @author yuanke
 */
@Slf4j
@Component
@Order(10)
public class ApiEndpointScanner implements ApplicationRunner {

    private final RequestMappingHandlerMapping requestMappingHandlerMapping;
    private final ApiEndpointMapper apiEndpointMapper;
    private final MenuMapper menuMapper;
    private final MenuApiMapper menuApiMapper;
    private final RoleService roleService;
    private final PermissionCatalogMapper permissionCatalogMapper;

    /**
     * 模块汉化对照：Controller 类名（去 Controller 后缀）→ 中文模块名。
     * 权限页接口列表/筛选、角色接口权限树全按该字段展示与分组；鉴权只认 (method, path)，改名无副作用。
     * 未收录的控制器回落英文类名（管理员可在接口页手工改）。
     */
    private static final Map<String, String> MODULE_ZH = Map.ofEntries(
            Map.entry("Agent", "智能体"),
            Map.entry("AgentEval", "智能体评测"),
            Map.entry("ApiEndpoint", "接口管理"),
            Map.entry("ApiKey", "API 密钥"),
            Map.entry("Artifact", "产物"),
            Map.entry("Auth", "登录认证"),
            Map.entry("Chat", "对话"),
            Map.entry("Config", "系统配置"),
            Map.entry("Department", "部门"),
            Map.entry("DescCache", "图片描述缓存"),
            Map.entry("Document", "文档"),
            Map.entry("Evaluation", "检索评估"),
            Map.entry("Graph", "知识图谱"),
            Map.entry("Goal", "目标模式"),
            Map.entry("IdentityAdmin", "身份管理"),
            Map.entry("KnowledgeBase", "知识库"),
            Map.entry("Knowledge", "知识块"),
            Map.entry("Market", "市场"),
            Map.entry("Mcp", "MCP 工具"),
            Map.entry("Memory", "长期记忆"),
            Map.entry("Menu", "菜单"),
            Map.entry("Ocr", "解析引擎"),
            Map.entry("Oidc", "单点登录"),
            Map.entry("Ops", "运维保障"),
            Map.entry("Workspace", "工作区"),
            Map.entry("WorkspaceFileView", "项目文件"),
            Map.entry("Provider", "模型供应商"),
            Map.entry("Credential", "工作流凭据"),
            Map.entry("Notification", "站内通知"),
            Map.entry("Manual", "帮助中心"),
            Map.entry("Qa", "问答看板"),
            Map.entry("RetrievalDebug", "检索调试"),
            Map.entry("Role", "角色"),
            Map.entry("Saml", "SAML 认证"),
            Map.entry("SandboxToolCallback", "沙箱工具"),
            Map.entry("Scim", "SCIM 同步"),
            Map.entry("ServiceAccount", "服务账号"),
            Map.entry("Sandbox", "沙盒"),
            Map.entry("Schedule", "任务调度"),
            Map.entry("ScheduledJob", "定时任务"),
            Map.entry("SearchIndex", "搜索索引"),
            Map.entry("Share", "公开分享"),
            Map.entry("Skill", "技能"),
            Map.entry("ToolInventory", "工具清单"),
            Map.entry("Trace", "执行追踪"),
            Map.entry("Audit", "审计事件"),
            Map.entry("Tenant", "租户管理"),
            Map.entry("UsageStats", "使用统计"),
            Map.entry("User", "用户"),
            Map.entry("WebPush", "消息推送"),
            Map.entry("Workflow", "工作流"),
            Map.entry("WorkflowApi", "工作流开放接口"));

    /**
     * 授权点中文展示名：key = {@code @Permission} 的 code。
     * <p>目录表与权限页用它做主标题；未收录的 code 回落编码，新增授权点不会显示空白。
     * 管理员在页面手工改过的名称优先（回填只覆盖 name == code 的存量行）。</p>
     */
    private static final Map<String, String> PERMISSION_ZH = Map.ofEntries(
            Map.entry("agent:delete", "删除智能体"),
            Map.entry("agent:publish", "发布智能体"),
            Map.entry("agentEval:read", "查看智能体评测"),
            Map.entry("agentEval:write", "运行智能体评测"),
            Map.entry("agent:read", "查看智能体"),
            Map.entry("agent:write", "编辑智能体"),
            Map.entry("api-endpoint:manage", "管理接口登记"),
            Map.entry("api-endpoint:read", "查看接口登记"),
            Map.entry("apikey:delete", "删除 API 密钥"),
            Map.entry("apikey:read", "查看 API 密钥"),
            Map.entry("apikey:write", "创建 API 密钥"),
            Map.entry("artifact:delete", "删除产物"),
            Map.entry("artifact:read", "查看产物"),
            Map.entry("artifact:write", "管理产物"),
            Map.entry("audit:read", "查看审计事件"),
            Map.entry("audit:verify", "校验审计链"),
            Map.entry("chat:approve", "审批对话操作"),
            Map.entry("chat:goal", "使用目标模式"),
            Map.entry("chat:tool-output", "调用工具输出"),
            Map.entry("chat:use", "使用对话"),
            Map.entry("config:manage", "修改系统配置"),
            Map.entry("config:read", "查看系统配置"),
            Map.entry("credential:delete", "删除凭据"),
            Map.entry("credential:read", "查看凭据"),
            Map.entry("credential:write", "管理凭据"),
            Map.entry("department:manage", "管理部门"),
            Map.entry("department:read", "查看部门"),
            Map.entry("desc-cache:manage", "管理描述缓存"),
            Map.entry("document:admin", "管理全部文档"),
            Map.entry("document:delete", "删除文档"),
            Map.entry("document:read", "查看文档"),
            Map.entry("document:restore", "恢复文档"),
            Map.entry("document:write", "编辑文档"),
            Map.entry("eval:read", "查看检索评估"),
            Map.entry("eval:write", "执行检索评估"),
            Map.entry("graph:build", "构建知识图谱"),
            Map.entry("graph:delete", "删除知识图谱"),
            Map.entry("graph:read", "查看知识图谱"),
            Map.entry("identity:manage", "管理认证源"),
            Map.entry("identity:read", "查看认证源"),
            Map.entry("kb:delete", "删除知识库"),
            Map.entry("kb:export", "导出知识库"),
            Map.entry("kb:import", "导入知识库"),
            Map.entry("kb:read", "查看知识库"),
            Map.entry("kb:write", "管理知识库"),
            Map.entry("knowledge:admin", "管理全部知识库"),
            Map.entry("knowledge:delete", "删除知识"),
            Map.entry("knowledge:read", "查看知识"),
            Map.entry("knowledge:write", "编辑知识"),
            Map.entry("manual:sync", "同步内置手册"),
            Map.entry("market:install", "安装市场项"),
            Map.entry("market:publish", "上架市场项"),
            Map.entry("market:read", "浏览市场"),
            Map.entry("mcp:delete", "删除 MCP 服务"),
            Map.entry("mcp:read", "查看 MCP 服务"),
            Map.entry("mcp:write", "管理 MCP 服务"),
            Map.entry("menu:manage", "管理菜单"),
            Map.entry("menu:read", "查看菜单"),
            Map.entry("ocr:read", "使用 OCR"),
            Map.entry("ops:manage", "管理运维"),
            Map.entry("ops:read", "查看运维"),
            Map.entry("project:delete", "删除工作区"),
            Map.entry("project:read", "查看工作区"),
            Map.entry("project:write", "管理工作区"),
            Map.entry("provider:delete", "删除模型供应商"),
            Map.entry("provider:read", "查看模型供应商"),
            Map.entry("provider:write", "管理模型供应商"),
            Map.entry("retrieval-debug:run", "运行检索调试"),
            Map.entry("role:manage", "管理角色与权限"),
            Map.entry("role:read", "查看角色与权限"),
            Map.entry("sandbox:read", "查看沙箱"),
            Map.entry("sandbox:run", "运行沙箱"),
            Map.entry("schedule:admin", "管理定时任务"),
            Map.entry("scheduled:delete", "删除定时任务"),
            Map.entry("scheduled:read", "查看定时任务"),
            Map.entry("scheduled:run", "运行定时任务"),
            Map.entry("scheduled:write", "编辑定时任务"),
            Map.entry("search-index:manage", "管理搜索索引"),
            Map.entry("self:memory", "管理个人记忆"),
            Map.entry("self:notification", "管理个人通知"),
            Map.entry("self:password", "修改个人密码"),
            Map.entry("self:preference", "管理个人偏好"),
            Map.entry("service-account:manage", "管理服务账号"),
            Map.entry("service-account:read", "查看服务账号"),
            Map.entry("session:delete", "删除会话"),
            Map.entry("session:read", "查看会话"),
            Map.entry("session:share", "分享会话"),
            Map.entry("session:write", "编辑会话"),
            Map.entry("skill:delete", "删除技能"),
            Map.entry("skill:read", "查看技能"),
            Map.entry("skill:write", "管理技能"),
            Map.entry("stats:read", "查看使用统计"),
            Map.entry("tenant:manage", "管理租户"),
            Map.entry("tenant:read", "查看租户"),
            Map.entry("trace:manage", "管理链路追踪"),
            Map.entry("trace:read", "查看链路追踪"),
            Map.entry("user:delete", "删除成员"),
            Map.entry("user:read", "查看成员"),
            Map.entry("user:write", "管理成员"),
            Map.entry("webpush:manage", "管理消息推送"),
            Map.entry("workflow:api", "调用工作流"),
            Map.entry("workflow:approve", "审批工作流"),
            Map.entry("workflow:delete", "删除工作流"),
            Map.entry("workflow:export", "导出工作流"),
            Map.entry("workflow:publish", "发布工作流"),
            Map.entry("workflow:read", "查看工作流"),
            Map.entry("workflow:run", "运行工作流"),
            Map.entry("workflow:write", "编辑工作流"));


    /**
     * 默认菜单归属对照：Controller 类名（去 Controller 后缀）→ 内置菜单 id 列表（支持多归属，
     * 如部门接口同时用于「成员管理」与「权限管理」）。菜单 id 见 {@code RbacSeedRunner.BUILTIN_MENUS}。
     * <p>仅作启动期登记的默认值，管理员可在权限页调整；归属只决定权限配置页的分组展示与勾选联动，
     * 不参与鉴权。未收录的 Controller（登录/通知/个人资产等）不归属，接口进「其他接口」分组。</p>
     */
    private static final Map<String, List<String>> DEFAULT_MENUS = Map.ofEntries(
            Map.entry("Agent", List.of("menu-agents-tab-agents")),
            Map.entry("AgentEval", List.of("menu-agents-tab-eval")),
            Map.entry("ApiEndpoint", List.of("menu-permissions")),
            Map.entry("ApiKey", List.of("menu-settings")),
            Map.entry("Artifact", List.of("menu-artifacts")),
            Map.entry("Chat", List.of("menu-chat")),
            Map.entry("Config", List.of("menu-settings")),
            Map.entry("Credential", List.of("menu-agents-tab-providers")),
            Map.entry("Department", List.of("menu-members", "menu-permissions")),
            Map.entry("Document", List.of("menu-knowledge")),
            Map.entry("Evaluation", List.of("menu-evaluation")),
            Map.entry("Graph", List.of("menu-knowledge")),
            Map.entry("Knowledge", List.of("menu-knowledge")),
            Map.entry("KnowledgeBase", List.of("menu-knowledge")),
            Map.entry("Mcp", List.of("menu-agents-tab-mcp")),
            Map.entry("Menu", List.of("menu-permissions")),
            Map.entry("Ocr", List.of("menu-settings")),
            Map.entry("Ops", List.of("menu-security")),
            Map.entry("OidcProvider", List.of("menu-oidc-providers")),
            Map.entry("Provider", List.of("menu-agents-tab-providers")),
            Map.entry("Qa", List.of("menu-dashboard")),
            Map.entry("RetrievalDebug", List.of("menu-evaluation")),
            Map.entry("Role", List.of("menu-permissions")),
            Map.entry("ServiceAccount", List.of("menu-service-accounts", "menu-permissions")),
            Map.entry("Schedule", List.of("menu-agents-tab-scheduled")),
            Map.entry("ScheduledJob", List.of("menu-agents-tab-scheduled")),
            Map.entry("SearchIndex", List.of("menu-settings")),
            Map.entry("Share", List.of("menu-agents-tab-agents")),
            Map.entry("Skill", List.of("menu-agents-tab-skills")),
            Map.entry("ToolInventory", List.of("menu-settings")),
            Map.entry("Trace", List.of("menu-dashboard")),
            Map.entry("Audit", List.of("menu-audit-events")),
            Map.entry("Tenant", List.of("menu-members")),
            Map.entry("Quota", List.of("menu-dashboard")),
            Map.entry("UsageStats", List.of("menu-stats")),
            Map.entry("User", List.of("menu-members")),
            // 工作流 Tab：管理端 CRUD（Workflow）与开放接口（WorkflowApi，API Key 触发）同属该 Tab。
            Map.entry("Workflow", List.of("menu-agents-tab-workflow")),
            Map.entry("WorkflowApi", List.of("menu-agents-tab-workflow")));

    /**
     * 显式构造而非 {@code @RequiredArgsConstructor}：
     * 容器里 {@code RequestMappingHandlerMapping} 不止一个（actuator 的 {@code controllerEndpointHandlerMapping}
     * 也是它的子类），必须按 bean 名限定。否则只能靠编译期 {@code -parameters} 保留形参名做按名兜底解析，
     * 一旦手工 javac 忘了加该参数（pom 里是 {@code <parameters>true</parameters>}），启动即歧义失败。
     */
    public ApiEndpointScanner(
            @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping requestMappingHandlerMapping,
            ApiEndpointMapper apiEndpointMapper,
                              MenuMapper menuMapper,
                              MenuApiMapper menuApiMapper,
                              RoleService roleService,
                              PermissionCatalogMapper permissionCatalogMapper) {
        this.requestMappingHandlerMapping = requestMappingHandlerMapping;
        this.apiEndpointMapper = apiEndpointMapper;
        this.menuMapper = menuMapper;
        this.menuApiMapper = menuApiMapper;
        this.roleService = roleService;
        this.permissionCatalogMapper = permissionCatalogMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            scan();
        } catch (Exception e) {
            log.warn("[ApiScan] 接口扫描失败（不阻塞启动，鉴权按库内既有数据执行）: {}", e.getMessage());
        }
    }

    void scan() {
        // 默认菜单归属的前提数据：现存菜单 id（退役/删除的菜单不可再建归属）与已有归属的接口 id（幂等判定）
        Set<String> validMenuIds = menuMapper.selectList(null).stream().map(Menu::getId).collect(Collectors.toSet());
        Set<String> boundApiIds = new HashSet<>(menuApiMapper.boundApiIds());

        Map<RequestMappingInfo, HandlerMethod> handlerMethods = requestMappingHandlerMapping.getHandlerMethods();
        ScanContext ctx = createContext(validMenuIds, boundApiIds);
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : handlerMethods.entrySet()) {
            processHandler(ctx, e.getKey(), e.getValue());
        }
        int added = insertEndpointsInBatch(ctx.toInsert);
        // 新登记接口的默认归属：按菜单批量 INSERT ... SELECT，只绑定库里真实存在的接口行
        int bound = bindMenuEntries(ctx.newApiIdsByMenu);
        BackfillResult backfill = bindBackfillMenus(ctx.backfillApiIdsByMenu);
        if (added > 0){ roleService.invalidateEndpointCache(); }
        if (backfill.bound > 0){ log.info("[ApiScan] 默认菜单归属补齐：{} 个存量接口（此前零归属）", backfill.apis); }
        // 授权点：注解回写存量行 + 目录表登记。两者都幂等：注解未变则零写
        int permUpdated = applyPermissionUpdates(ctx);
        int catalogCount = registerPermissionsInBatch(ctx.permissionCatalog);
        if (permUpdated > 0 || catalogCount > 0) {
            log.info("[ApiScan] 授权点回写 {} 个端点，授权点目录同步 {} 个",
                    permUpdated, catalogCount);
        }
        // 标注覆盖自检：受控端点未标注 → WARN 逐条列出。判定侧对未标注端点只放管理员级，
        // 所以漏标不会造成越权，但会让普通角色突然 403——启动日志必须点名。
        if (!ctx.unannotated.isEmpty()) {
            log.warn("[ApiScan] 存在未标注 @Permission 的受控端点（{} 个，非管理员角色将 403）：{}",
                    ctx.unannotated.size(), ctx.unannotated);
        }
        // 已退役端点清理：本次扫描没再命中的**内置登记**行（builtin=1）说明控制器或方法已删。
        // 不删就是权限页上的僵尸条目——接口清单里还列着、角色还能勾，实际打过去 404。
        // 手工登记的行（builtin=0，非 Spring 端点或管理员自建的修正）一律不动。
        // 与 RbacSeedRunner 的 RETIRED_MENUS 同一口径：机制退场后归属数据跟着退场，不留旧副本。
        int pruned = pruneRetiredEndpoints(ctx);
        if (pruned > 0) {
            roleService.invalidateEndpointCache();
            log.info("[ApiScan] 清理已退役端点：{} 个（扫描不再命中，行与菜单/角色归属一并删除）", pruned);
        }
        log.info("[ApiScan] 接口扫描完成：命中 {} 个端点，新登记 {} 个，默认菜单归属 {} 条", ctx.total, added, bound);
    }

    /** 初始化扫描上下文：载入已登记接口（(method, path) → 接口）作为幂等参照 */
    private ScanContext createContext(Set<String> validMenuIds, Set<String> boundApiIds) {
        ScanContext ctx = new ScanContext(validMenuIds, boundApiIds);
        for (ApiEndpoint a : apiEndpointMapper.selectList(null)) {
            ctx.existing.put(a.getMethod().toUpperCase() + " " + a.getPath(), a);
        }
        return ctx;
    }

    /** 处理一个 HandlerMethod：解析默认归属与授权点，并展开其全部路径×方法组合 */
    private void processHandler(ScanContext ctx, RequestMappingInfo info, HandlerMethod hm) {
        List<String> defMenus = resolveDefaultMenus(hm, ctx.validMenuIds);
        String perm = resolvePermission(hm);
        if (perm != null){ ctx.permissionCatalog.put(perm, resolveModule(hm)); }
        ctx.hm = hm;
        ctx.defMenus = defMenus;
        ctx.perm = perm;

        Set<String> patterns = extractPatterns(info);
        Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
        for (String pattern : patterns) {
            processPattern(ctx, pattern, methods);
        }
    }

    private void processPattern(ScanContext ctx, String pattern, Set<RequestMethod> methods) {
        if (pattern == null || !pattern.startsWith("/api/")){ return; }
        List<String> ms = methods.isEmpty() ? List.of("ALL")
                : methods.stream().map(Enum::name).sorted().toList();
        for (String m : ms) {
            processEndpoint(ctx, pattern, m);
        }
    }

    private void processEndpoint(ScanContext ctx, String pattern, String m) {
        HandlerMethod hm = ctx.hm;
        List<String> defMenus = ctx.defMenus;
        String perm = ctx.perm;
        ctx.total++;
        String key = m + " " + pattern;
        ctx.liveKeys.add(key);
        ApiEndpoint existed = ctx.existing.get(key);
        if (existed != null) {
            handleExistingEndpoint(ctx, pattern, m, existed);
            return;
        }
        ApiEndpoint api = new ApiEndpoint();
        api.setId(UUID.randomUUID().toString().replace("-", ""));
        api.setMethod(m);
        api.setPath(pattern);
        api.setName(resolveName(hm));
        api.setModule(resolveModule(hm));
        api.setPermissionCode(perm);
        api.setBuiltin(1);
        ctx.toInsert.add(api);
        ctx.existing.put(key, api);
        addMenuBindings(ctx.newApiIdsByMenu, defMenus, api.getId());
        if (perm == null && needsAnnotation(controllerKey(hm), m, pattern)) {
            ctx.unannotated.add(m + " " + pattern);
        }
    }

    private void handleExistingEndpoint(ScanContext ctx, String pattern, String m, ApiEndpoint existed) {
        HandlerMethod hm = ctx.hm;
        List<String> defMenus = ctx.defMenus;
        String perm = ctx.perm;
        // 幂等补齐：内置接口、当前零归属、命中默认对照 → 待绑定（已有任一归属则不动，尊重管理员调整）
        if (!defMenus.isEmpty() && isBuiltin(existed) && !ctx.boundApiIds.contains(existed.getId())) {
            addMenuBindings(ctx.backfillApiIdsByMenu, defMenus, existed.getId());
        }
        // 授权点回写：仅内置行（扫描器所有物）；注解变了或此前未标注 → 幂等更新。
        // 方法级注解对同方法多路径只可能给出一个值，注解冲突在编译期/映射期已不存在
        if (perm != null && isBuiltin(existed) && !perm.equals(existed.getPermissionCode())) {
            ctx.permissionUpdates.put(existed.getId(), existed);
            existed.setPermissionCode(perm);
        }
        if (perm == null && needsAnnotation(controllerKey(hm), m, pattern)) {
            ctx.unannotated.add(m + " " + pattern);
        }
    }

    private void addMenuBindings(Map<String, List<String>> byMenu, List<String> defMenus, String apiId) {
        for (String menuId : defMenus) {
            byMenu.computeIfAbsent(menuId, k -> new ArrayList<>()).add(apiId);
        }
    }

    private int bindMenuEntries(Map<String, List<String>> apiIdsByMenu) {
        int bound = 0;
        for (Map.Entry<String, List<String>> e : apiIdsByMenu.entrySet()) {
            bound += bindMenuInBatch(e.getKey(), e.getValue());
        }
        return bound;
    }

    private BackfillResult bindBackfillMenus(Map<String, List<String>> apiIdsByMenu) {
        int backfilled = 0;
        int backfillApis = 0;
        for (Map.Entry<String, List<String>> e : apiIdsByMenu.entrySet()) {
            backfillApis += e.getValue().size();
            backfilled += bindMenuInBatch(e.getKey(), e.getValue());
        }
        return new BackfillResult(backfilled, backfillApis);
    }

    private int applyPermissionUpdates(ScanContext ctx) {
        int permUpdated = 0;
        for (ApiEndpoint api : ctx.permissionUpdates.values()) {
            try {
                ApiEndpoint patch = new ApiEndpoint();
                patch.setId(api.getId());
                patch.setPermissionCode(api.getPermissionCode());
                apiEndpointMapper.updateById(patch);
                permUpdated++;
            } catch (Exception ex) {
                log.debug("[ApiScan] 授权点回写跳过 {} {}: {}", api.getMethod(), api.getPath(), ex.getMessage());
            }
        }
        return permUpdated;
    }

    private int pruneRetiredEndpoints(ScanContext ctx) {
        int pruned = 0;
        for (ApiEndpoint a : ctx.existing.values()) {
            if (!isBuiltin(a)){ continue; }
            if (ctx.liveKeys.contains(a.getMethod().toUpperCase() + " " + a.getPath())){ continue; }
            menuApiMapper.unbindByApi(a.getId());
            apiEndpointMapper.deleteById(a.getId());
            pruned++;
        }
        return pruned;
    }

    /** 扫描累积状态：幂等参照、待插入行、菜单绑定与授权点回写队列 */
    private static final class ScanContext {
        private final Set<String> validMenuIds;
        private final Set<String> boundApiIds;
        /** 幂等参照：(method, path) → 已登记接口 */
        private final Map<String, ApiEndpoint> existing = new ConcurrentHashMap<>();
        /** 本轮扫描命中的 (method path) 全集，用于收尾清理已退役端点 */
        private final Set<String> liveKeys = new HashSet<>();
        private final List<ApiEndpoint> toInsert = new ArrayList<>();
        /** 默认菜单归属：按菜单聚合接口 id，循环结束后逐菜单批量绑定（新登记接口与零归属存量接口共用） */
        private final Map<String, List<String>> newApiIdsByMenu = new LinkedHashMap<>();
        private final Map<String, List<String>> backfillApiIdsByMenu = new LinkedHashMap<>();
        /** 授权点：注解读取结果回写存量行 + 目录表登记 */
        private final Map<String, ApiEndpoint> permissionUpdates = new LinkedHashMap<>();
        private final Map<String, String> permissionCatalog = new LinkedHashMap<>();
        private final List<String> unannotated = new ArrayList<>();
        /** 当前处理的 HandlerMethod 及其默认菜单归属、授权点（逐个 HandlerMethod 顺序覆盖） */
        private HandlerMethod hm;
        private List<String> defMenus;
        private String perm;
        private int total;

        private ScanContext(Set<String> validMenuIds, Set<String> boundApiIds) {
            this.validMenuIds = validMenuIds;
            this.boundApiIds = boundApiIds;
        }
    }

    /** 存量接口默认归属补齐结果：绑定条数与涉及的接口数 */
    private record BackfillResult(int bound, int apis) {
    }

    /** 单条批量 INSERT 的行数上限：96 表空库首次启动时把 600+ 条逐条 autocommit 压成几条批量语句 */
    private static final int BATCH_SIZE = 300;

    /** 批量登记新接口；整批失败时回落逐条插入并跳过冲突行，保证单条坏数据不拖垮其余登记 */
    private int insertEndpointsInBatch(List<ApiEndpoint> toInsert) {
        int added = 0;
        for (int from = 0; from < toInsert.size(); from += BATCH_SIZE) {
            List<ApiEndpoint> chunk = toInsert.subList(
                    from, Math.min(from + BATCH_SIZE, toInsert.size()));
            try {
                added += apiEndpointMapper.insertBatchIgnore(chunk);
            } catch (Exception batchEx) {
                for (ApiEndpoint api : chunk) {
                    try {
                        added += apiEndpointMapper.insert(api);
                    } catch (Exception ex) {
                        log.debug("[ApiScan] 登记跳过 {} {}: {}", api.getMethod(), api.getPath(), ex.getMessage());
                    }
                }
            }
        }
        return added;
    }

    /** 按菜单批量绑定接口（只绑定 c_ai_api 中存在的 id）；单条批量失败回落逐条绑定 */
    private int bindMenuInBatch(String menuId, List<String> apiIds) {
        int bound = 0;
        for (int from = 0; from < apiIds.size(); from += BATCH_SIZE) {
            List<String> chunk = apiIds.subList(
                    from, Math.min(from + BATCH_SIZE, apiIds.size()));
            try {
                bound += menuApiMapper.bindExistingBatch(menuId, chunk);
            } catch (Exception batchEx) {
                for (String apiId : chunk) {
                    bound += menuApiMapper.bind(menuId, apiId);
                }
            }
        }
        return bound;
    }

    /** 批量登记授权点目录 + 回填存量中文名；单条批量失败回落逐条处理。返回同步的授权点数 */
    private int registerPermissionsInBatch(Map<String, String> permissionCatalog) {
        List<Map<String, String>> entries = new ArrayList<>(permissionCatalog.size());
        for (Map.Entry<String, String> e : permissionCatalog.entrySet()) {
            Map<String, String> row = new HashMap<>();
            row.put("code", e.getKey());
            row.put("name", permissionDisplayName(e.getKey()));
            row.put("module", e.getValue());
            entries.add(row);
        }
        for (int from = 0; from < entries.size(); from += BATCH_SIZE) {
            List<Map<String, String>> chunk = entries.subList(
                    from, Math.min(from + BATCH_SIZE, entries.size()));
            try {
                permissionCatalogMapper.registerBatch(chunk);
            } catch (Exception batchEx) {
                for (Map<String, String> row : chunk) {
                    try {
                        permissionCatalogMapper.register(
                                row.get("code"), row.get("name"), row.get("module"));
                        permissionCatalogMapper.backfillNameIfSame(
                                row.get("code"), row.get("name"));
                    } catch (Exception ex) {
                        log.debug("[ApiScan] 授权点目录登记跳过 {}: {}", row.get("code"), ex.getMessage());
                    }
                }
            }
        }
        return entries.size();
    }

    /** 兼容 Spring 5/6：PathPattern（默认）与 AntPathMatcher 两种条件 */
    @SuppressWarnings("deprecation")
    private static Set<String> extractPatterns(RequestMappingInfo info) {
        if (info.getPathPatternsCondition() != null) {
            return info.getPathPatternsCondition().getPatternValues();
        }
        PatternsRequestCondition pc = info.getPatternsCondition();
        return pc == null ? Set.of() : pc.getPatterns();
    }

    /** 接口名：@Operation summary 优先（AnnotatedElementUtils 兼容组合注解），缺失回落 Class#method */
    private static String resolveName(HandlerMethod hm) {
        try {
            Method m = hm.getMethod();
            Operation op = AnnotatedElementUtils.findMergedAnnotation(m, Operation.class);
            if (op != null && op.summary() != null && !op.summary().isBlank()){ return op.summary().trim(); }
            return hm.getBeanType().getSimpleName() + "#" + m.getName();
        } catch (Exception e) {
            return hm.getBeanType().getSimpleName();
        }
    }

    /** 模块：Controller 类名去 Controller 后缀，按 {@link #MODULE_ZH} 汉化（未收录回落英文键，管理员可在接口页手工归类） */
    private static String resolveModule(HandlerMethod hm) {
        String key = controllerKey(hm);
        return MODULE_ZH.getOrDefault(key, key);
    }

    /**
     * 设计上的公开通道控制器：整类不需要 @Permission——它们走显式公开端点集，
     * 标注反而会被误当受控端点。仅影响标注自检的豁免名单，不参与任何判定。
     * 注意 {@code Auth} 里若混入受控端点（如自助改密），A2 标注扫描时按端点单独标，不受本豁免影响。
     */
    private static final Set<String> PUBLIC_CONTROLLER_KEYS = Set.of(
            "Share", "Scim", "Auth", "Oidc", "Saml", "WorkspaceFileView",
            "SandboxToolCallback", "ToolInventory");

    /** 端点级公开豁免（与 isPublicUserEndpoint 白名单里的公开只读/公开写入口一一对应） */
    private static final Set<String> PUBLIC_ENDPOINTS = Set.of(
            "GET /api/ai/agent/available",
            "GET /api/ai/auth/me",
            "GET /api/ai/config/public",
            "GET /api/ai/manual/documents",
            "GET /api/ai/manual/documents/{id}/content",
            "GET /api/ai/provider/available",
            "POST /api/ai/tenant/apply");

    /** 标注自检是否需要盯这个端点：公开通道控制器与显式公开端点豁免 */
    private static boolean needsAnnotation(String controllerKey, String method, String path) {
        if (PUBLIC_CONTROLLER_KEYS.contains(controllerKey)){ return false; }
        return !PUBLIC_ENDPOINTS.contains(method + " " + path);
    }

    /** 授权点归属：方法级 {@code @Permission} 优先，缺省回落类级默认；都没有 → null（未标注） */
    private static String resolvePermission(HandlerMethod hm) {
        try {
            Permission onMethod = AnnotatedElementUtils.findMergedAnnotation(hm.getMethod(), Permission.class);
            if (onMethod != null && !onMethod.value().isBlank()){ return onMethod.value().trim(); }
            Permission onClass = AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), Permission.class);
            if (onClass != null && !onClass.value().isBlank()){ return onClass.value().trim(); }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 授权点展示名：中文名优先，未收录回落编码 */
    private static String permissionDisplayName(String code) {
        return PERMISSION_ZH.getOrDefault(code, code);
    }

    /** 默认菜单归属：Controller 对照表 ∩ 现存菜单（未收录或菜单已退役 → 空，接口显示在「其他接口」分组） */
    private static List<String> resolveDefaultMenus(HandlerMethod hm, Set<String> validMenuIds) {
        List<String> menus = DEFAULT_MENUS.getOrDefault(controllerKey(hm), List.of());
        if (menus.isEmpty()){ return List.of(); }
        return menus.stream().filter(validMenuIds::contains).toList();
    }

    /** Controller 键：类名去 Controller 后缀（模块汉化与菜单归属对照共用） */
    private static String controllerKey(HandlerMethod hm) {
        String n = hm.getBeanType().getSimpleName();
        return n.endsWith("Controller") ? n.substring(0, n.length() - "Controller".length()) : n;
    }

    private static boolean isBuiltin(ApiEndpoint api) {
        return api.getBuiltin() != null && api.getBuiltin() == 1;
    }
}
