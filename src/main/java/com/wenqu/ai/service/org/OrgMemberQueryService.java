package com.wenqu.ai.service.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wenqu.ai.mapper.DepartmentMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserRoleMapper;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.UserIdentity;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.vo.org.DepartmentVo;
import com.wenqu.ai.vo.user.IdentityBindingVo;
import com.wenqu.ai.vo.user.MemberOverviewVo;
import com.wenqu.ai.vo.user.UserPageVo;
import com.wenqu.ai.vo.user.UserRowVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.auth.IdentityService;
import com.wenqu.ai.service.tenant.TenantInviteService;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * 成员管理的查询、分页、CSV 导出与概览统计。
 *
 * <p>从 {@link OrgService} 拆出，读写分离后本类只负责读路径与导出。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrgMemberQueryService {

    /** 分页单页上限（前端可选 20/50/100；截住是防有人拿 size 参数把全表再捞一遍） */
    private static final int PAGE_MAX_SIZE = 100;

    /** 导出行数上限（超出即截断并标注，不静默少导） */
    public static final int EXPORT_MAX_ROWS = 10000;

    private final UserMapper userMapper;
    private final DepartmentMapper departmentMapper;
    private final UserRoleService userRoleService;
    private final UserRoleMapper userRoleMapper;
    private final IdentityService identityService;
    private final TenantInviteService tenantInviteService;

    public List<User> listUsers() {
        return userMapper.selectList(
                new LambdaQueryWrapper<User>().orderByAsc(User::getUsername));
    }

    /**
     * 用户列表（含多角色）：User 全字段 + {@code roles}（角色集，多角色数据源）+
     * {@code role}（主角色，管理员优先——前端单角色展示的兼容口径）。
     */
    public List<UserRowVo> listUsersWithRoles() {
        // 平台级（superadmin）看得到全部租户的成员：把成员挪进别的租户之后，
        // 若名单也按本租户过滤，就再也没有入口把他改回来——管理动作不能留这种死路。
        // 只放开这份名单，其它数据列表仍按本人租户过滤（跨租户读别人的知识库/会话不是管理成员所需）。
        if (com.wenqu.ai.util.RequestUser.superadmin()) {
            return com.wenqu.ai.util.TenantContext.asPlatform(this::listUsersWithRolesScoped);
        }
        return listUsersWithRolesScoped();
    }

    private List<UserRowVo> listUsersWithRolesScoped() {
        List<UserRowVo> out = new ArrayList<>();
        for (User u : listUsers()) {
            List<String> roles = userRoleService.rolesOf(u.getUid());
            // D-5：IdP 授予的明细（role_code → granted_by）——成员页据此把组映射角色置灰
            //（界面一直写着「组映射授予的角色在成员管理中不可改」，此前没实现：勾了也勾不动 IdP 行，
            // 表现为静默无效）。enabledRoles 取启用角色全集，与 roles 对齐口径。
            Map<String, String> roleSources = new LinkedHashMap<>();
            for (UserRole ur : userRoleMapper.selectList(
                    new LambdaQueryWrapper<UserRole>()
                            .eq(UserRole::getUid, u.getUid()))) {
                roleSources.put(ur.getRoleCode(), ur.getGrantedBy());
            }
            // 身份来源（统一身份表）：成员管理「单点登录」列与解绑判定的数据源
            List<IdentityBindingVo> ids = new ArrayList<>();
            for (var i : identityService.listOf(u.getUid())) {
                ids.add(new IdentityBindingVo(i.getProviderId(), i.getExternalId()));
            }
            out.add(userRow(u, roles, roleSources, null, ids));
        }
        return out;
    }

    /** 成员行装配（实体全字段 + 角色/来源/临期/身份）。 */
    private static UserRowVo userRow(User u, List<String> roles, Map<String, String> roleSources,
                                     Map<String, String> roleExpires, List<IdentityBindingVo> identities) {
        return new UserRowVo(
                u.getUid(), u.getUsername(), u.getEmail(), u.getDepartmentId(), u.getTenantId(),
                u.getStatus(), u.getLoginFailCount(), u.getLockedUntil(), u.getTokenEpoch(),
                u.getLastLoginTime(), u.getDefaultModel(), u.getMemoryEnabled(), u.getAvatar(),
                u.getMenuPref(), u.getCreateTime(), u.getUpdateTime(),
                roles, roles.isEmpty() ? "user" : roles.get(0), roleSources, roleExpires, identities);
    }

    /**
     * 成员分页查询（含成员管理页新增的两个筛选维度）。
     * <p>{@code authSource}：认证方式——空=不限，{@code local}=本地账号（无外部绑定），否则为认证源 id。
     * {@code roleSource}：角色来源——空=不限，{@code manual} / {@code idp}。
     * <p>这两个维度落在关联表上（c_ai_user_identity / c_ai_user_role），走子查询而非把 uid 全量拉回内存
     * 再 IN 过滤——成员到万级时 IN 列表会撑爆 SQL 长度。
     */
    public UserPageVo pageUsers(OrgService.MemberFilter f) {
        // 平台级看全部租户的成员，与 listUsersWithRoles 同一口径（跨租户挪人后不能没有找回入口）
        if (com.wenqu.ai.util.RequestUser.superadmin()) {
            return com.wenqu.ai.util.TenantContext.asPlatform(() -> pageUsersScoped(f));
        }
        return pageUsersScoped(f);
    }

    /**
     * 成员列表的查询条件构造（分页查询与导出共用同一套筛选口径）。
     */
    private LambdaQueryWrapper<User> buildMemberQuery(OrgService.MemberFilter f) {
        LambdaQueryWrapper<User> w = new LambdaQueryWrapper<>();
        applyKeyword(w, f.keyword());
        applyDepartment(w, f);
        applyStatus(w, f.status());
        // 会话治理的风险口径：锁定中 / 连续失败达到阈值 / 长期未登录（从未登录也算长期未登录）
        applyLocked(w, f.locked());
        applyMinFail(w, f.minFail());
        applyInactiveDays(w, f.inactiveDays());
        applyLoggedInToday(w, f.loggedInToday());
        applyRoleSource(w, f.roleSource());
        applyAuthSource(w, f.authSource());
        return w;
    }

    private static void applyKeyword(LambdaQueryWrapper<User> w, String keyword) {
        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty()) {
            w.and(q -> q.like(User::getUsername, kw).or().like(User::getUid, kw));
        }
    }

    private static void applyDepartment(LambdaQueryWrapper<User> w, OrgService.MemberFilter f) {
        if (f.departmentId() != null && !f.departmentId().isBlank()){ w.eq(User::getDepartmentId, f.departmentId()); }
        // 未分配部门：空部门 id 也算「未分配」（存的是空串而不是 NULL，两种都要覆盖）
        if (f.unassigned()) {
            w.and(q -> q.isNull(User::getDepartmentId).or().eq(User::getDepartmentId, ""));
        }
    }

    private static void applyStatus(LambdaQueryWrapper<User> w, Integer status) {
        if (status != null){ w.eq(User::getStatus, status); }
    }

    private static void applyLocked(LambdaQueryWrapper<User> w, Boolean locked) {
        if (Boolean.TRUE.equals(locked)){ w.gt(User::getLockedUntil, java.time.LocalDateTime.now()); }
    }

    private static void applyMinFail(LambdaQueryWrapper<User> w, Integer minFail) {
        if (minFail != null && minFail > 0){ w.ge(User::getLoginFailCount, minFail); }
    }

    private static void applyInactiveDays(LambdaQueryWrapper<User> w, Integer inactiveDays) {
        if (inactiveDays != null && inactiveDays > 0) {
            var cutoff = java.time.LocalDateTime.now().minusDays(inactiveDays);
            w.and(q -> q.lt(User::getLastLoginTime, cutoff).or().isNull(User::getLastLoginTime));
        }
    }

    private static void applyLoggedInToday(LambdaQueryWrapper<User> w, Boolean loggedInToday) {
        if (Boolean.TRUE.equals(loggedInToday)) {
            w.ge(User::getLastLoginTime, java.time.LocalDate.now().atStartOfDay());
        }
    }

    private static void applyRoleSource(LambdaQueryWrapper<User> w, String roleSource) {
        // 角色来源筛选：挂在该来源角色上的账号（过期行不算——过期即失效）
        if (roleSource != null && !roleSource.isBlank()) {
            w.apply("uid IN (SELECT uid FROM c_ai_user_role WHERE granted_by = {0} " +
                    "AND (expire_at IS NULL OR expire_at > {1}))",
                    roleSource.trim().toLowerCase(), java.time.LocalDateTime.now());
        }
    }

    private static void applyAuthSource(LambdaQueryWrapper<User> w, String authSource) {
        // 认证方式筛选：绑定了该认证源 / 没有任何外部绑定（本地账号）
        if (authSource == null || authSource.isBlank()) {
            return;
        }
        String src = authSource.trim();
        if ("local".equalsIgnoreCase(src)) {
            // 本地账号 = 无任何外部身份绑定；用 NOT EXISTS 子查询，避免把「有绑定的人」全拉回来做差集
            w.apply("NOT EXISTS (SELECT 1 FROM c_ai_user_identity i WHERE i.uid = c_ai_user.uid)");
        } else {
            w.apply("uid IN (SELECT uid FROM c_ai_user_identity WHERE provider_id = {0})", src);
        }
    }

    private UserPageVo pageUsersScoped(OrgService.MemberFilter f) {
        int p = Math.max(1, f.page());
        int s = Math.min(PAGE_MAX_SIZE, Math.max(1, f.size()));
        LambdaQueryWrapper<User> w = buildMemberQuery(f);
        w.orderByDesc(User::getLastLoginTime).orderByAsc(User::getUsername);
        var pg = userMapper.selectPage(new Page<User>(p, s), w);

        List<String> uids = new ArrayList<>();
        for (User u : pg.getRecords()){ uids.add(u.getUid()); }
        var identities = identityService.mapOfUids(uids);
        // 角色行一次取回（逐人查就是 20 次查询/页）
        var roleRows = userRoleService.roleRowsOfUids(uids);

        List<UserRowVo> items = new ArrayList<>();
        for (User u : pg.getRecords()) {
            List<String> roles = userRoleService.rolesOf(u.getUid());
            // D-5：IdP 授予的明细（role_code → granted_by）——成员页据此把组映射角色置灰
            //（界面一直写着「组映射授予的角色在成员管理中不可改」，此前没实现：勾了也勾不动 IdP 行，
            // 表现为静默无效）。enabledRoles 取启用角色全集，与 roles 对齐口径。
            Map<String, String> roleSources = new LinkedHashMap<>();
            // 临时授权的到期时刻也一并带出：成员页「角色与来源」列要显示临期天数，
            // 不用再单独发一次 /role/expiring（那是全租户清单，成员页只关心本页的人）
            Map<String, String> roleExpires = new LinkedHashMap<>();
            for (UserRole ur : roleRows.getOrDefault(u.getUid(), List.of())) {
                roleSources.put(ur.getRoleCode(), ur.getGrantedBy());
                if (ur.getExpireAt() != null) {
                    roleExpires.put(ur.getRoleCode(), ur.getExpireAt().toString());
                }
            }
            List<IdentityBindingVo> ids = new ArrayList<>();
            for (var i : identities.getOrDefault(u.getUid(), List.of())) {
                ids.add(new IdentityBindingVo(i.getProviderId(), i.getExternalId()));
            }
            items.add(userRow(u, roles, roleSources, roleExpires, ids));
        }
        return new UserPageVo(pg.getTotal(), items, p, s);
    }

    /**
     * 导出成员名单为 CSV（与列表同一套筛选条件）。
     * <p>写 CSV 的行数上限 {@link #EXPORT_MAX_ROWS}：万级名单一次性导出既慢又没人会打开，
     * 超限时截断并在末尾标注——不能静默只导出一半。
     */
    public long exportMembersCsv(OrgService.MemberFilter f, Writer w) throws IOException {
        if (com.wenqu.ai.util.RequestUser.superadmin()) {
            final long[] n = new long[1];
            com.wenqu.ai.util.TenantContext.asPlatform(() -> {
                try {
                    n[0] = exportMembersCsvScoped(f, w);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
            return n[0];
        }
        return exportMembersCsvScoped(f, w);
    }

    private long exportMembersCsvScoped(OrgService.MemberFilter f, Writer w)
            throws IOException {
        LambdaQueryWrapper<User> qw = buildMemberQuery(f);
        qw.orderByDesc(User::getLastLoginTime).orderByAsc(User::getUsername);
        List<User> rows = userMapper.selectList(qw);
        List<String> uids = new ArrayList<>();
        for (User u : rows){ uids.add(u.getUid()); }
        var identities = identityService.mapOfUids(uids);
        var roleRows = userRoleService.roleRowsOfUids(uids);
        // 部门名映射（导出里给名字而不是 id）
        Map<String, String> deptNames = new LinkedHashMap<>();
        for (DepartmentVo d : listDepartments()){ deptNames.put(d.id(), d.name()); }

        w.write("登录账号,昵称,部门,角色,角色来源,认证方式,状态,最近登录\n");
        long n = 0;
        for (User u : rows) {
            if (n >= EXPORT_MAX_ROWS) {
                w.write("# 已达导出行数上限 " + EXPORT_MAX_ROWS + " 行，后续记录未导出\n");
                break;
            }
            Map<String, String> sources = roleSources(roleRows.getOrDefault(u.getUid(), List.of()));
            List<String> roles = userRoleService.rolesOf(u.getUid());
            String roleText = roleText(roles, sources);
            String authText = authText(identities.getOrDefault(u.getUid(), List.of()));
            String dept = deptName(u, deptNames);
            w.write(csvCell(u.getUid()) + "," + csvCell(u.getUsername()) + "," + csvCell(dept) + ","
                    + csvCell(roleText) + "," + csvCell(authText) + ","
                    + csvCell(u.getStatus() != null && u.getStatus() == 0 ? "已禁用" : "启用") + ","
                    + csvCell(loginText(u)) + "\n");
            n++;
        }
        w.flush();
        return n;
    }

    private static Map<String, String> roleSources(List<UserRole> roleRows) {
        Map<String, String> sources = new LinkedHashMap<>();
        for (UserRole ur : roleRows) {
            sources.put(ur.getRoleCode(), ur.getGrantedBy());
        }
        return sources;
    }

    private static String roleText(List<String> roles, Map<String, String> sources) {
        StringBuilder roleText = new StringBuilder();
        for (String code : roles) {
            if (roleText.length() > 0){ roleText.append(' '); }
            roleText.append(code);
            String src = sources.get(code);
            if (src != null){ roleText.append('(').append(src).append(')'); }
        }
        return roleText.toString();
    }

    private static String authText(List<UserIdentity> identities) {
        StringBuilder authText = new StringBuilder();
        for (var i : identities) {
            if (authText.length() > 0){ authText.append(' '); }
            authText.append(i.getProviderId());
        }
        if (authText.length() == 0){ authText.append("local"); }
        return authText.toString();
    }

    private static String deptName(User u, Map<String, String> deptNames) {
        return u.getDepartmentId() == null || u.getDepartmentId().isBlank()
                ? "未分配" : deptNames.getOrDefault(u.getDepartmentId(), u.getDepartmentId());
    }

    private static String loginText(User u) {
        return u.getLastLoginTime() == null ? "从未登录" : u.getLastLoginTime()
                .toString().replace('T', ' ');
    }

    private List<DepartmentVo> listDepartments() {
        return departmentMapper.selectList(
                        new LambdaQueryWrapper<com.wenqu.ai.model.Department>()
                                .orderByAsc(com.wenqu.ai.model.Department::getName))
                .stream().map(d -> new DepartmentVo(d.getId(), d.getName(), d.getDescription(), d.getParentId(),
                        d.getDeleted(), d.getCreateTime(), d.getUpdateTime()))
                .toList();
    }

    /** CSV 单元格转义（引号/逗号/换行） */
    private static String csvCell(String v) {
        if (v == null){ return ""; }
        if (v.indexOf(',') < 0 && v.indexOf('"') < 0 && v.indexOf('\n') < 0 && v.indexOf('\r') < 0){ return v; }
        return '"' + v.replace("\"", "\"\"") + '"';
    }

    /**
     * 成员域概览（成员管理页首屏统计条）：规模 + 风险 + 在途事项。
     * <p>只读聚合，不写任何表、不影响鉴权缓存；失败时由前端降级为「—」，列表照常可用。
     * <p>口径说明：
     * <ul>
     *   <li>在途邀请数来自本租户的租户邀请表（{@code effectiveStatus=active}）；</li>
     *   <li>临期授权 = 7 天内到期的角色绑定行（过期行不算——过期即失效）；</li>
     *   <li>认证方式分布中「本地账号」= 没有任何外部身份绑定（不能靠总数减，重复绑定会算错）。</li>
     * </ul>
     */
    public MemberOverviewVo memberOverview() {
        // 平台级看全部租户的成员，与 listUsersWithRoles / pageUsers 同一口径
        if (com.wenqu.ai.util.RequestUser.superadmin()) {
            return com.wenqu.ai.util.TenantContext.asPlatform(this::memberOverviewScoped);
        }
        return memberOverviewScoped();
    }

    private MemberOverviewVo memberOverviewScoped() {
        var now = java.time.LocalDateTime.now();
        var todayStart = java.time.LocalDate.now().atStartOfDay();
        var inactiveCutoff = now.minusDays(30);

        // 规模与风险：一次聚合算完，不为凑几个数字发六七个请求
        Map<String, Object> stats = null;
        try {
            stats = userMapper.memberStats(todayStart, inactiveCutoff, now);
        } catch (Exception e) {
            log.warn("[MEMBER] 成员概览统计失败（前端降级显示「—」）: {}", e.getMessage());
        }

        // 在途邀请：只算还能用的（有效且未过期未用尽）
        long pendingInvites;
        try {
            pendingInvites = tenantInviteService.countPending();
        } catch (Exception e) {
            log.warn("[MEMBER] 在途邀请数统计失败: {}", e.getMessage());
            pendingInvites = 0L;
        }
        // 临期授权：7 天内到期的角色行
        long expiringGrants;
        try {
            expiringGrants = userRoleService.expiringWithinDays(7).size();
        } catch (Exception e) {
            log.warn("[MEMBER] 临期授权数统计失败: {}", e.getMessage());
            expiringGrants = 0L;
        }
        return new MemberOverviewVo(
                num(stats, "total"),
                num(stats, "active"),
                num(stats, "disabled"),
                num(stats, "unassigned"),
                num(stats, "loggedInToday"),
                num(stats, "inactive30d"),
                num(stats, "locked"),
                pendingInvites,
                expiringGrants,
                authSourceCounts(),
                departmentCounts());
    }

    /** 认证方式分布：local + 各认证源。 */
    private Map<String, Long> authSourceCounts() {
        Map<String, Long> byAuthSource = new LinkedHashMap<>();
        try {
            byAuthSource.put("local", userMapper.localAccountCount());
            for (Map<String, Object> row : userMapper.authSourceCounts()) {
                Object pid = row.get("providerId");
                if (pid == null){ continue; }
                byAuthSource.put(String.valueOf(pid), num(row, "cnt"));
            }
        } catch (Exception e) {
            log.warn("[MEMBER] 认证方式分布统计失败: {}", e.getMessage());
        }
        return byAuthSource;
    }

    /** 部门人数分布：部门树的人数徽标（部门页签用）。 */
    private Map<String, Long> departmentCounts() {
        Map<String, Long> deptCounts = new LinkedHashMap<>();
        try {
            for (Map<String, Object> row : userMapper.departmentMemberCounts()) {
                Object did = row.get("departmentId");
                if (did == null){ continue; }
                deptCounts.put(String.valueOf(did), num(row, "cnt"));
            }
        } catch (Exception e) {
            log.warn("[MEMBER] 部门人数分布统计失败: {}", e.getMessage());
        }
        return deptCounts;
    }

    /** 统计值取值（DB 返回的 SUM 可能为 null——空表时 SUM(CASE...) 是 null 不是 0） */
    private static long num(Map<String, Object> row, String key) {
        if (row == null){ return 0L; }
        Object v = row.get(key);
        if (v == null){ return 0L; }
        if (v instanceof Number n){ return n.longValue(); }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
