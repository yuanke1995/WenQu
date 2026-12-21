package com.wenqu.ai.service.org;

import com.wenqu.ai.mapper.ApiEndpointMapper;
import com.wenqu.ai.mapper.MenuApiMapper;
import com.wenqu.ai.mapper.MenuMapper;
import com.wenqu.ai.mapper.PermissionCatalogMapper;
import com.wenqu.ai.mapper.RoleDataScopeMapper;
import com.wenqu.ai.mapper.RoleMapper;
import com.wenqu.ai.mapper.RoleMenuMapper;
import com.wenqu.ai.mapper.RolePermissionMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserRoleMapper;
import com.wenqu.ai.model.Role;
import com.wenqu.ai.vo.rbac.DenyRuleVo;
import com.wenqu.ai.vo.rbac.PermissionCatalogVo;
import com.wenqu.ai.vo.rbac.RoleDataScopeVo;
import com.wenqu.ai.vo.rbac.RoleMemberVo;
import com.wenqu.ai.vo.rbac.RoleOptionVo;
import com.wenqu.ai.vo.rbac.RoleOverviewVo;
import com.wenqu.ai.vo.rbac.RoleVo;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.session.ReplicaCoordination;

/**
 * 角色服务（RBAC 核心）：角色 CRUD、管理员判定、接口鉴权匹配、菜单/接口绑定。
 * <p>
 * 鉴权入口（每请求都会走，故全走内存缓存）：
 * <ul>
 *   <li>{@link #isAdminCode(String)}：内置 superadmin/admin 直通；自定义角色看 {@code admin_flag=1 且 status=1}。
 *       角色表极小（≤几十行），缓存为全量快照，任何角色写操作后整体失效重建。</li>
 *   <li>{@link #canAccessAny(Collection, String, String)}：唯一的接口判定入口——
 *       端点 → 授权点（{@code c_ai_api.permission_code}，扫描器按 {@code @Permission} 写入）
 *       → 角色授权点绑定（{@code c_ai_role_permission}）。未标注端点只有管理员级可达，
 *       未绑定一律拒绝（fail-closed 由拦截器保证）。</li>
 * </ul>
 * 缓存一致性（多副本）：写操作后经 {@code ReplicaCoordination} 广播让所有副本当场失效，
 * 主通道是广播；快照另带 60s TTL（与 {@code UserRoleService} 同口径）作为
 * 单机 / 无 Redis / 广播丢包形态下的兜底——权限回收最迟 60s 生效，不再依赖重启。
 * Redis 不可用时广播如实失败（原语层已兜底），TTL 是唯一保险，系统照常运行。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RoleService {
    /** 统一审计事件：同一份格式串派生日志与结构化事件，不再两处抄 */
    private final AuditService audit;

    /** 跨副本角色失效广播频道（scope=role|api；本副本自己发的已被原语层滤掉） */
    public static final String CHANNEL_RBAC_INVALIDATE = "rbac:invalidate";

    private final RoleMapper roleMapper;
    private final RoleMenuMapper roleMenuMapper;
    private final MenuMapper menuMapper;
    private final MenuApiMapper menuApiMapper;
    private final ApiEndpointMapper apiEndpointMapper;
    private final UserMapper userMapper;
    private final UserRoleMapper userRoleMapper;
    private final RolePermissionMapper rolePermissionMapper;
    private final PermissionCatalogMapper permissionCatalogMapper;
    private final RoleDataScopeMapper roleDataScopeMapper;
    private final ResourceVisibilityService resourceVisibilityService;
    private final ReplicaCoordination replicaCoordination;

    // ==================== 缓存（按租户键控） ====================

    /**
     * 每租户一份角色快照：角色/绑定全部按租户隔离后，判定热路径必须按
     * {@code TenantContext} 键控取各自的快照，否则 A 租户能读到 B 租户的角色定义（直接越权源）。
     * 键规则：平台视图（asPlatform）与未绑定线程（启动任务/调度器）共用 {@link #PLATFORM_KEY}
     * ——这两类线程本来就跨租户遍历，快照不做租户过滤；
     * 绑定态请求按租户各建各的。表小（每租户 ≤几十行），整份重建成本可忽略。
     */
    record Snap(Map<String, Role> roles,
                Map<String, List<String>> menuBindings,
                Map<String, RolePermBinding> permBindings,
                long expireAt) {
        static Snap empty() {
            return new Snap(Map.of(), Map.of(), Map.of(), 0L);
        }
    }

    /** 角色的授权点绑定：allow 集 + deny 行（deny → 是否豁免；exempt=true 只压本角色） */
    record RolePermBinding(Set<String> allows, Map<String, Boolean> denies) {
    }

    /** 端点 → 授权点 的匹配条目（pattern 路径单列，热路径少做一次精确查找） */
    record ApiPermEntry(String method, String path, String perm) {
    }

    /** 端点 → 授权点 的精确映射（"METHOD path"/"ALL path" → perm；不含 {id} 占位路径） */
    private volatile Map<String, String> apiPermExact = Map.of();

    /** 端点 → 授权点 的 pattern 条目（路径含占位符，AntPathMatcher 逐个匹配） */
    private volatile List<ApiPermEntry> apiPermPatterns = List.of();

    /** apiPerm 快照是否已构建（全库无标注时靠它避免每请求重建） */
    private volatile boolean apiPermLoaded = false;

    private final ConcurrentHashMap<String, Snap> snapshots = new ConcurrentHashMap<>();

    /** 启动即订阅跨副本失效广播：别的副本改了角色/绑定，本副本当场清快照。订阅失败只告警（退化为仅 TTL） */
    @PostConstruct
    void subscribeReplicaInvalidation() {
        RoleEventSupport.subscribeReplicaInvalidation(this);
    }

    /** 只清本地（被动过期与收到远端广播时用；不广播，否则两台副本互相触发成死循环）。 */
    void clearApiPermLocal() {
        apiPermExact = Map.of();
        apiPermPatterns = List.of();
        apiPermLoaded = false;
    }

    /**
     * 角色或其绑定变化后调用：本地整体失效（表小，重建成本低）+ 广播其它副本当场失效。
     * 写路径统一走这里；被动过期与广播接收侧走 {@code invalidateCachesLocal()}。
     */
    public synchronized void invalidateCaches() {
        RoleEventSupport.invalidateCaches(this);
    }

    /** 端点表变化（扫描登记/增删改）后调用：失效「端点→授权点」映射 + 广播 */
    public synchronized void invalidateEndpointCache() {
        RoleEventSupport.invalidateEndpointCache(this);
    }

    // ==================== 授权点判定 ====================

    /**
     * 多角色接口鉴权（唯一判定入口）：端点 → 授权点（{@code @Permission} 扫描结果）→ 角色绑定。
     * <ul>
     *   <li>未标注授权点的端点：只有管理员级可达（新端点默认对管理员开，其余拒绝，fail-closed）；</li>
     *   <li>其余走 {@link #judgePermission}：全局 deny 压过一切，管理员级展开为全量 allow，
     *       普通角色按 allow 并集（exempt deny 只压本角色）。</li>
     * </ul>
     */
    public boolean canAccessAny(Collection<String> roles, String method, String path) {
        return RoleAccessJudge.canAccessAny(this, roles, method, path);
    }

    /**
     * 授权点直查（控制器内 adminGuard.isAdmin() 的替代判定入口）。
     * 语义与端点判定一致：全局 deny 压过一切；管理员级 = 全量 allow（仍受 deny）；
     * 其余角色按 allow 并集（exempt deny 只压本角色）。
     */
    public boolean hasPermission(Collection<String> roles, String permission) {
        return RoleAccessJudge.hasPermission(this, roles, permission);
    }

    /** 端点归属的授权点：精确 (method|ALL, path) → 占位 pattern 匹配；未标注/未登记 → null */
    public String permissionOfEndpoint(String method, String path) {
        return RoleSnapshotCache.permissionOfEndpoint(this, method, path);
    }

    /** 某角色的 allow 授权点集（权限页回显 / 反查用） */
    public List<String> allowPermissionsOfRole(String role) {
        return RoleAccessJudge.allowPermissionsOfRole(this, role);
    }

    /**
     * 用户的「有效授权点」视图（D-3）：各角色 allow 并集 − 全局 deny；
     * 管理员级返回 admin 标记 + 全局 deny 清单（B1 降级后管理员不再万能，deny 要显形）。
     */
    public EffectivePermissions effectivePermissionsOfUser(Collection<String> roles) {
        return RoleAccessJudge.effectivePermissionsOfUser(this, roles);
    }

    /** 有效授权点的中间结果（角色页组装视图用）。 */
    public record EffectivePermissions(List<String> permissions, List<String> globalDenies) {
    }

    // ==================== 判定（每请求热路径） ====================#

    /**
     * 是否管理员级角色：内置 superadmin/admin 恒真；
     * 自定义角色需 {@code admin_flag=1} 且 {@code status=1}；角色不存在/停用 → false（fail-closed）。
     */
    public boolean isAdminCode(String role) {
        return RoleAccessJudge.isAdminCode(this, role);
    }

    /** 角色集合中任一为管理员级（多角色并集判定：并集放大权限） */
    public boolean isAdminAny(Collection<String> roles) {
        return RoleAccessJudge.isAdminAny(this, roles);
    }

    /** 角色是否存在且启用（OrgService 用户建档校验用；内置角色恒存在——种子兜底） */
    public boolean existsActive(String role) {
        return RoleAccessJudge.existsActive(this, role);
    }

    /** 管理员级角色编码全集（内置 superadmin/admin + 自定义 admin_flag=1；锁死保护用） */
    public List<String> adminCodes() {
        return RoleAccessJudge.adminCodes(this);
    }

    /** 角色绑定的菜单 id（/auth/me 下发侧边栏用） */
    public List<String> menuIdsOf(String role) {
        return RoleSnapshotCache.menuIdsOf(this, role);
    }

    // ==================== 角色 CRUD ====================

    /** 角色列表（内置在前，其余按编码排序；平台视图混排多租户时带 tenantId 供前端标注） */
    public List<RoleVo> list() {
        return RoleQuerySupport.list(this);
    }

    /** 角色下拉选项（用户建档用：仅启用角色，含内置） */
    public List<RoleOptionVo> options() {
        return RoleQuerySupport.options(this);
    }

    public Role get(String code) {
        return RoleQuerySupport.get(this, code);
    }

    @Transactional
    public Role create(String code, String name, String description, Integer adminFlag) {
        return RoleCommandSupport.create(this, code, name, description, adminFlag);
    }

    /**
     * 编辑角色。内置角色仅允许改名称/描述（admin_flag/status/builtin 由代码语义锁定，
     * 防止把内置管理员改停用导致全员锁死）；自定义角色可改全部可编辑字段。
     */
    @Transactional
    public void update(String code, String name, String description, Integer adminFlag, Integer status) {
        RoleCommandSupport.update(this, RoleCommandSupport.roleUpdate(code, name, description, adminFlag, status));
    }

    /** 删除角色：内置不可删；仍有用户挂靠不可删；级联清绑定 */
    @Transactional
    public void delete(String code) {
        RoleCommandSupport.delete(this, code);
    }

    // ==================== 菜单 / 接口绑定 ====================

    /**
     * 权限页唯一写入路径：菜单 + 授权点 allow + deny，一次事务全量替换。
     * <p>判定数据源只有 {@code c_ai_role_permission} 一张表。
     *
     * @param denies null=本次不动 deny 行；空表=清空
     */
    @Transactional
    public void savePermissionPoints(String code, List<String> menuIds, List<String> permissionCodes,
                                     List<Map<String, Object>> denies) {
        RoleCommandSupport.savePermissionPoints(this, code, menuIds, permissionCodes, denies);
    }

    /**
     * 保存角色的 deny 规则（B2 全量替换，只动 deny 行）：{permissionCode, exempt} 列表。
     * deny 落在授权点粒度；exempt=1 表示只在该角色内部生效、不压其它角色给的 allow（D3 豁免）。
     */
    @Transactional
    public void saveDenyRules(String code, List<Map<String, Object>> denies) {
        RoleCommandSupport.saveDenyRules(this, code, denies);
    }

    /** 某角色的 deny 行（权限页回显） */
    public List<DenyRuleVo> denyRulesOfRole(String code) {
        return RoleCommandSupport.denyRulesOfRole(this, code);
    }

    /** 各角色成员数（角色列表出参用；一次全量，表小） */
    public Map<String, Long> memberCountsByRole() {
        return RoleQuerySupport.memberCountsByRole(this);
    }

    /** 角色成员清单（谁挂着这个角色；granted_by 区分手动/IdP 授予） */
    public List<RoleMemberVo> membersOfRole(String code) {
        return RoleQuerySupport.membersOfRole(this, code);
    }

    /** 授权点 → 绑定角色清单全量映射（接口页「已授权角色」列用，D-1） */
    public Map<String, List<String>> rolesByPermission() {
        return RoleQuerySupport.rolesByPermission(this);
    }

    /** 菜单 → 可见角色清单（菜单页「可见角色」列用；只读反查，不参与鉴权） */
    public Map<String, List<String>> rolesByMenu() {
        return RoleQuerySupport.rolesByMenu(this);
    }

    /**
     * 权限域概览（权限页首屏与角色统计）：一次聚合角色、菜单、接口、授权点与临期授权。
     * <p>只读展示口径，不写任何表、不影响鉴权缓存。</p>
     */
    public RoleOverviewVo overview() {
        return RoleOverviewSupport.overview(this);
    }

    // ==================== 数据范围 ====================

    /** 某角色的数据范围（无行=own，谁建归谁） */
    public RoleDataScopeVo dataScopeOf(String code) {
        return RoleQuerySupport.dataScopeOf(this, code);
    }

    /** 保存角色数据范围（C2：角色自带数据范围，资源侧无共享入口） */
    @Transactional
    public void saveDataScope(String code, String scopeType, String departmentId) {
        RoleCommandSupport.saveDataScope(this, code, scopeType, departmentId);
    }

    /** 授权点目录（权限页分组展示；事实源在代码注解，此处只读） */
    public List<PermissionCatalogVo> permissionCatalog() {
        return RoleQuerySupport.permissionCatalog(this);
    }

    // ---- 协作者访问口（包内） ----

    AuditService audit() {
        return audit;
    }

    RoleMapper roleMapper() {
        return roleMapper;
    }

    RoleMenuMapper roleMenuMapper() {
        return roleMenuMapper;
    }

    MenuMapper menuMapper() {
        return menuMapper;
    }

    MenuApiMapper menuApiMapper() {
        return menuApiMapper;
    }

    ApiEndpointMapper apiEndpointMapper() {
        return apiEndpointMapper;
    }

    UserMapper userMapper() {
        return userMapper;
    }

    UserRoleMapper userRoleMapper() {
        return userRoleMapper;
    }

    RolePermissionMapper rolePermissionMapper() {
        return rolePermissionMapper;
    }

    PermissionCatalogMapper permissionCatalogMapper() {
        return permissionCatalogMapper;
    }

    RoleDataScopeMapper roleDataScopeMapper() {
        return roleDataScopeMapper;
    }

    ResourceVisibilityService resourceVisibilityService() {
        return resourceVisibilityService;
    }

    ReplicaCoordination replicaCoordination() {
        return replicaCoordination;
    }

    ConcurrentHashMap<String, Snap> snapshotsMap() {
        return snapshots;
    }

    Map<String, String> apiPermExactMap() {
        return apiPermExact;
    }

    List<ApiPermEntry> apiPermPatternsList() {
        return apiPermPatterns;
    }

    boolean apiPermLoadedFlag() {
        return apiPermLoaded;
    }

    void storeApiPermSnapshot(Map<String, String> exact, List<ApiPermEntry> patterns) {
        apiPermExact = exact;
        apiPermPatterns = patterns;
        apiPermLoaded = true;
    }
}
