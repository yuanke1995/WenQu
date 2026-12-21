package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.mapper.DepartmentMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Department;
import com.wenqu.ai.model.User;
import com.wenqu.ai.vo.org.DepartmentVo;
import com.wenqu.ai.vo.user.IdentityBindingVo;
import com.wenqu.ai.vo.user.MemberOverviewVo;
import com.wenqu.ai.vo.user.UserBatchFailureVo;
import com.wenqu.ai.vo.user.UserBatchVo;
import com.wenqu.ai.vo.user.UserCreatedVo;
import com.wenqu.ai.vo.user.UserPageVo;
import com.wenqu.ai.vo.user.UserPreferenceVo;
import com.wenqu.ai.vo.user.UserRowVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 组织管理：部门与用户的增删改查（供「成员管理」页与「共享范围」选择器使用）。
 * <p>
 * 鉴权仍由前置网关完成；本服务只维护画像/归属（部门、角色、状态）。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrgService {
    /** 统一审计事件：同一份格式串派生日志与结构化事件，不再两处抄 */
    private final AuditService audit;


    private static final String UID_PATTERN = "[A-Za-z0-9_@.\\-]+";
    private static final int NAME_MAX = 100;

    private final DepartmentMapper departmentMapper;
    private final UserMapper userMapper;
    private final AuthService authService;
    private final ModelRegistryService modelRegistryService;
    private final RoleService roleService;
    private final UserRoleService userRoleService;
    private final IdentityService identityService;
    /** 在途邀请数（成员概览条用）——邀请的「还能用」口径由它单点定义 */
    private final TenantInviteService tenantInviteService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final com.wenqu.ai.mapper.UserRoleMapper userRoleMapper;
    private final AppProperties properties;
    /** 账号删除时一并清理个人记忆文件（MEMORY.md + 日账）；不清理会在磁盘上留下无主数据。 */
    private final com.wenqu.ai.memory.MemoryService memoryService;

    /** 上传头像 URL 前缀（与 ImageWebConfig 资源映射、前端渲染口径一致） */
    private static final String AVATAR_URL_PREFIX = "/ai/images/avatar/";

    // ==================== 部门 ====================

    /**
     * 成员管理类写操作在 superadmin 下走平台视图。
     * <p>两个原因，第二个更要命：
     * <ol>
     *   <li>成员名单对 superadmin 是跨租户摊开的，写侧仍按本租户过滤就会出现「看得见、点保存说用户不存在」；</li>
     *   <li>{@code updateById} 会被拼上 {@code WHERE uid = ? AND tenant_id = ?}，匹配 0 行时<b>一声不响</b>——
     *       界面提示「已保存」而什么都没改，正是本仓最忌讳的静默失效。</li>
     * </ol>
     * 租户管理员（role=admin，非 superadmin）不在放开范围内：他只管本租户的成员。
     * 本人自助类操作（改自己的昵称/头像/偏好）不走这里——那些线程上绑的就是他自己的租户。
     */
    private <T> T asPlatformIfSuper(java.util.function.Supplier<T> body) {
        return com.wenqu.ai.util.TenantContext.asPlatformIfSuper(body);
    }

    private void asPlatformIfSuperVoid(Runnable body) {
        com.wenqu.ai.util.TenantContext.asPlatformIfSuper(body);
    }

    public List<DepartmentVo> listDepartments() {
        return departmentMapper.selectList(
                        new LambdaQueryWrapper<Department>().orderByAsc(Department::getName))
                .stream().map(OrgService::deptVo).toList();
    }

    /** 部门实体 → 视图。 */
    private static DepartmentVo deptVo(Department d) {
        return new DepartmentVo(d.getId(), d.getName(), d.getDescription(), d.getParentId(),
                d.getDeleted(), d.getCreateTime(), d.getUpdateTime());
    }

    /** 新建部门（树形：parentId 空=根；父须存在） */
    public DepartmentVo createDepartment(String name, String description, String parentId) {
        String n = normalizeName(name, "部门名称");
        ensureDeptNameUnique(n, null);
        Department d = new Department();
        d.setParentId(validateDeptParent(parentId, null));
        d.setName(n);
        d.setDescription(trimOrNull(description));
        departmentMapper.insert(d);
        audit.record("[AUDIT] 新建部门 id={} name={} parent={}", d.getId(), n, d.getParentId());
        return deptVo(d);
    }

    /** 修改部门：父级变更做环检测（父不能是自己或自己的后代） */
    public void updateDepartment(String id, String name, String description, String parentId) {
        Department d = departmentMapper.selectById(id);
        if (d == null){ throw new BizException("部门不存在"); }
        String n = normalizeName(name, "部门名称");
        ensureDeptNameUnique(n, id);
        d.setParentId(validateDeptParent(parentId, id));
        d.setName(n);
        d.setDescription(trimOrNull(description));
        departmentMapper.updateById(d);
        audit.record("[AUDIT] 编辑部门 id={} name={} parent={}", id, n, d.getParentId());
    }

    /**
     * 删除部门：先校验无用户挂靠、无子部门；物理删除
     * （见 DepartmentMapper 注释，规避软删 + uk_name 的名称占位问题）。
     */
    public void deleteDepartment(String id) {
        Department d = departmentMapper.selectById(id);
        if (d == null){ throw new BizException("部门不存在"); }
        Long used = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getDepartmentId, id));
        if (used != null && used > 0) {
            throw new BizException("该部门下仍有 " + used + " 名用户，请先调整其归属");
        }
        Long children = departmentMapper.selectCount(
                new LambdaQueryWrapper<Department>().eq(Department::getParentId, id));
        if (children != null && children > 0) {
            throw new BizException("该部门下仍有 " + children + " 个子部门，请先删除或移出子部门");
        }
        departmentMapper.hardDeleteById(id);
        audit.record("[AUDIT] 删除部门 id={} name={}", id, d.getName());
    }

    // ==================== 用户 ====================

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
        List<UserRowVo> out = new java.util.ArrayList<>();
        for (User u : listUsers()) {
            List<String> roles = userRoleService.rolesOf(u.getUid());
            // D-5：IdP 授予的明细（role_code → granted_by）——成员页据此把组映射角色置灰
            //（界面一直写着「组映射授予的角色在成员管理中不可改」，此前没实现：勾了也勾不动 IdP 行，
            // 表现为静默无效）。enabledRoles 取启用角色全集，与 roles 对齐口径。
            java.util.Map<String, String> roleSources = new java.util.LinkedHashMap<>();
            for (com.wenqu.ai.model.UserRole ur : userRoleMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.wenqu.ai.model.UserRole>()
                            .eq(com.wenqu.ai.model.UserRole::getUid, u.getUid()))) {
                roleSources.put(ur.getRoleCode(), ur.getGrantedBy());
            }
            // 身份来源（统一身份表）：成员管理「单点登录」列与解绑判定的数据源
            List<IdentityBindingVo> ids = new java.util.ArrayList<>();
            for (var i : identityService.listOf(u.getUid())) {
                ids.add(new IdentityBindingVo(i.getProviderId(), i.getExternalId()));
            }
            out.add(userRow(u, roles, roleSources, null, ids));
        }
        return out;
    }

    /** 成员行装配（实体全字段 + 角色/来源/临期/身份）。 */
    private static UserRowVo userRow(User u, List<String> roles, java.util.Map<String, String> roleSources,
                                     java.util.Map<String, String> roleExpires, List<IdentityBindingVo> identities) {
        return new UserRowVo(
                u.getUid(), u.getUsername(), u.getEmail(), u.getDepartmentId(), u.getTenantId(),
                u.getStatus(), u.getLoginFailCount(), u.getLockedUntil(), u.getTokenEpoch(),
                u.getLastLoginTime(), u.getDefaultModel(), u.getMemoryEnabled(), u.getAvatar(),
                u.getMenuPref(), u.getCreateTime(), u.getUpdateTime(),
                roles, roles.isEmpty() ? "user" : roles.get(0), roleSources, roleExpires, identities);
    }

    /** 分页单页上限（前端可选 20/50/100；截住是防有人拿 size 参数把全表再捞一遍） */
    private static final int PAGE_MAX_SIZE = 100;

    /**
     * 成员分页查询——万级名单入口（「安全与运维 → 会话与访问」）。
     * <p>与 {@link #listUsersWithRoles()} 的分工是规模口径：那份按全表下发，给选择器和计数用；
     * 这份把关键字/部门/状态/风险口径（锁定、连续失败、长期未登录）压到 SQL 上，只补当页的角色与身份。
     * 全表那份一次请求就撑不住（逐人取身份无缓存，是 N+1 里唯一没有兜底的那一条）。
     * <p>排序固定按最近登录倒序：治理动作找的是「刚动过的人」；MySQL 下 NULL 沉底，从未登录的排最后。
     *
     * @return {@code {total, items, page, size}}，items 字段口径与 {@code /user/list} 一致
     */
    public UserPageVo pageUsers(String keyword, String departmentId, Integer status,
                                Boolean locked, Integer minFail, Integer inactiveDays,
                                Boolean loggedInToday, int page, int size) {
        return pageUsers(keyword, departmentId, status, locked, minFail, inactiveDays, loggedInToday,
                null, null, page, size);
    }

    /**
     * 成员分页查询（含成员管理页新增的两个筛选维度）。
     * <p>{@code authSource}：认证方式——空=不限，{@code local}=本地账号（无外部绑定），否则为认证源 id。
     * {@code roleSource}：角色来源——空=不限，{@code manual} / {@code idp}。
     * <p>这两个维度落在关联表上（c_ai_user_identity / c_ai_user_role），走子查询而非把 uid 全量拉回内存
     * 再 IN 过滤——成员到万级时 IN 列表会撑爆 SQL 长度。
     */
    public UserPageVo pageUsers(String keyword, String departmentId, Integer status,
                                Boolean locked, Integer minFail, Integer inactiveDays,
                                Boolean loggedInToday, String authSource, String roleSource,
                                int page, int size) {
        return pageUsers(keyword, departmentId, status, locked, minFail, inactiveDays, loggedInToday,
                authSource, roleSource, false, page, size);
    }

    /**
     * 成员分页查询（含成员管理页新增的两个筛选维度）。
     * <p>{@code authSource}：认证方式——空=不限，{@code local}=本地账号（无外部绑定），否则为认证源 id。
     * {@code roleSource}：角色来源——空=不限，{@code manual} / {@code idp}。
     * <p>这两个维度落在关联表上（c_ai_user_identity / c_ai_user_role），走子查询而非把 uid 全量拉回内存
     * 再 IN 过滤——成员到万级时 IN 列表会撑爆 SQL 长度。
     */
    public UserPageVo pageUsers(String keyword, String departmentId, Integer status,
                                Boolean locked, Integer minFail, Integer inactiveDays,
                                Boolean loggedInToday, String authSource, String roleSource,
                                boolean unassigned, int page, int size) {
        // 平台级看全部租户的成员，与 listUsersWithRoles 同一口径（跨租户挪人后不能没有找回入口）
        if (com.wenqu.ai.util.RequestUser.superadmin()) {
            return com.wenqu.ai.util.TenantContext.asPlatform(
                    () -> pageUsersScoped(keyword, departmentId, status, locked, minFail, inactiveDays,
                            loggedInToday, authSource, roleSource, unassigned, page, size));
        }
        return pageUsersScoped(keyword, departmentId, status, locked, minFail, inactiveDays, loggedInToday,
                authSource, roleSource, unassigned, page, size);
    }

    /**
     * 成员列表的查询条件构造（分页查询与导出共用同一套筛选口径）。
     */
    private LambdaQueryWrapper<User> buildMemberQuery(String keyword, String departmentId, Integer status,
                                                       Boolean locked, Integer minFail, Integer inactiveDays,
                                                       Boolean loggedInToday, String authSource, String roleSource,
                                                       boolean unassigned) {
        LambdaQueryWrapper<User> w = new LambdaQueryWrapper<>();
        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty()) {
            w.and(q -> q.like(User::getUsername, kw).or().like(User::getUid, kw));
        }
        if (departmentId != null && !departmentId.isBlank()){ w.eq(User::getDepartmentId, departmentId); }
        // 未分配部门：空部门 id 也算「未分配」（存的是空串而不是 NULL，两种都要覆盖）
        if (unassigned) {
            w.and(q -> q.isNull(User::getDepartmentId).or().eq(User::getDepartmentId, ""));
        }
        if (status != null){ w.eq(User::getStatus, status); }
        // 会话治理的风险口径：锁定中 / 连续失败达到阈值 / 长期未登录（从未登录也算长期未登录）
        if (Boolean.TRUE.equals(locked)){ w.gt(User::getLockedUntil, LocalDateTime.now()); }
        if (minFail != null && minFail > 0){ w.ge(User::getLoginFailCount, minFail); }
        if (inactiveDays != null && inactiveDays > 0) {
            LocalDateTime cutoff = LocalDateTime.now().minusDays(inactiveDays);
            w.and(q -> q.lt(User::getLastLoginTime, cutoff).or().isNull(User::getLastLoginTime));
        }
        if (Boolean.TRUE.equals(loggedInToday)) {
            w.ge(User::getLastLoginTime, java.time.LocalDate.now().atStartOfDay());
        }
        // 角色来源筛选：挂在该来源角色上的账号（过期行不算——过期即失效）
        if (roleSource != null && !roleSource.isBlank()) {
            w.apply("uid IN (SELECT uid FROM c_ai_user_role WHERE granted_by = {0} " +
                    "AND (expire_at IS NULL OR expire_at > {1}))",
                    roleSource.trim().toLowerCase(), LocalDateTime.now());
        }
        // 认证方式筛选：绑定了该认证源 / 没有任何外部绑定（本地账号）
        if (authSource != null && !authSource.isBlank()) {
            String src = authSource.trim();
            if ("local".equalsIgnoreCase(src)) {
                // 本地账号 = 无任何外部身份绑定；用 NOT EXISTS 子查询，避免把「有绑定的人」全拉回来做差集
                w.apply("NOT EXISTS (SELECT 1 FROM c_ai_user_identity i WHERE i.uid = c_ai_user.uid)");
            } else {
                w.apply("uid IN (SELECT uid FROM c_ai_user_identity WHERE provider_id = {0})", src);
            }
        }
        return w;
    }

    private UserPageVo pageUsersScoped(String keyword, String departmentId, Integer status,
                                       Boolean locked, Integer minFail, Integer inactiveDays,
                                       Boolean loggedInToday, String authSource, String roleSource,
                                       boolean unassigned, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(PAGE_MAX_SIZE, Math.max(1, size));
        LambdaQueryWrapper<User> w = buildMemberQuery(keyword, departmentId, status, locked, minFail,
                inactiveDays, loggedInToday, authSource, roleSource, unassigned);
        w.orderByDesc(User::getLastLoginTime).orderByAsc(User::getUsername);
        var pg = userMapper.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<User>(p, s), w);

        List<String> uids = new ArrayList<>();
        for (User u : pg.getRecords()){ uids.add(u.getUid()); }
        var identities = identityService.mapOfUids(uids);
        // 角色行一次取回（逐人查就是 20 次查询/页）
        var roleRows = userRoleService.roleRowsOfUids(uids);

        List<UserRowVo> items = new java.util.ArrayList<>();
        for (User u : pg.getRecords()) {
            List<String> roles = userRoleService.rolesOf(u.getUid());
            // D-5：IdP 授予的明细（role_code → granted_by）——成员页据此把组映射角色置灰
            //（界面一直写着「组映射授予的角色在成员管理中不可改」，此前没实现：勾了也勾不动 IdP 行，
            // 表现为静默无效）。enabledRoles 取启用角色全集，与 roles 对齐口径。
            java.util.Map<String, String> roleSources = new java.util.LinkedHashMap<>();
            // 临时授权的到期时刻也一并带出：成员页「角色与来源」列要显示临期天数，
            // 不用再单独发一次 /role/expiring（那是全租户清单，成员页只关心本页的人）
            java.util.Map<String, String> roleExpires = new java.util.LinkedHashMap<>();
            for (com.wenqu.ai.model.UserRole ur : roleRows.getOrDefault(u.getUid(), List.of())) {
                roleSources.put(ur.getRoleCode(), ur.getGrantedBy());
                if (ur.getExpireAt() != null) {
                    roleExpires.put(ur.getRoleCode(), ur.getExpireAt().toString());
                }
            }
            List<IdentityBindingVo> ids = new java.util.ArrayList<>();
            for (var i : identities.getOrDefault(u.getUid(), List.of())) {
                ids.add(new IdentityBindingVo(i.getProviderId(), i.getExternalId()));
            }
            items.add(userRow(u, roles, roleSources, roleExpires, ids));
        }
        return new UserPageVo(pg.getTotal(), items, p, s);
    }

    /**
     * 批量操作成员（成员管理页批量条用）。
     * <p><b>不新开写路径</b>：逐条调用既有的 {@link #updateUserScoped} 语义——
     * 「全量替换手动角色 + 原样带回到期时刻」的契约只有一处实现，批量走别的路就会漂。
     * <p>逐条独立成败：一条失败（角色不存在、最后一名管理员、IdP 角色不可改）不影响其它条，
     * 失败原因逐条回传，前端不吞错。
     *
     * @param action {@code setDepartment} / {@code addRoles} / {@code setStatus}
     * @return {@code {succeeded:[uid...], failed:[{uid, reason}]}}
     */
    public UserBatchVo batchUsers(String action, List<String> uids,
                                  String departmentId, List<String> addRoles, Integer status,
                                  boolean onlyIfBlank) {
        List<String> succeeded = new ArrayList<>();
        List<UserBatchFailureVo> failed = new ArrayList<>();
        if (uids == null || uids.isEmpty()) {
            return new UserBatchVo(succeeded, failed);
        }
        // 动作名统一小写比对（前端可能传驼峰）
        String act = action == null ? "" : action.trim().toLowerCase();
        for (String uid : uids) {
            if (uid == null || uid.isBlank()){ continue; }
            try {
                applyBatchOne(act, uid.trim(), departmentId, addRoles, status, onlyIfBlank);
                succeeded.add(uid.trim());
            } catch (Exception e) {
                failed.add(new UserBatchFailureVo(uid.trim(),
                        e.getMessage() == null ? "操作失败" : e.getMessage()));
            }
        }
        return new UserBatchVo(succeeded, failed);
    }

    /**
     * 单条批量动作：读当前状态 → 算目标状态 → 走既有 updateUserScoped。
     * <p>「批量追加角色」是在<b>现有手动角色之上</b>追加（不是替换）：替换是编辑弹窗的语义，
     * 批量里做替换会把没勾的角色悄悄清掉。
     */
    private void applyBatchOne(String action, String uid, String departmentId, List<String> addRoles,
                                Integer status, boolean onlyIfBlank) {
        if (!"setdepartment".equals(action) && !"addroles".equals(action) && !"setstatus".equals(action)) {
            throw new BizException("不支持的批量操作：" + action);
        }
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        // 当前手动角色与其到期时刻（编辑弹窗的 roleExpires 口径：只有手动行可改）
        java.util.Map<String, java.time.LocalDateTime> currentExpires = new java.util.LinkedHashMap<>();
        List<String> currentManual = new ArrayList<>();
        for (com.wenqu.ai.model.UserRole ur : userRoleMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.wenqu.ai.model.UserRole>()
                        .eq(com.wenqu.ai.model.UserRole::getUid, uid)
                        .eq(com.wenqu.ai.model.UserRole::getGrantedBy, "manual"))) {
            currentManual.add(ur.getRoleCode());
            if (ur.getExpireAt() != null){ currentExpires.put(ur.getRoleCode(), ur.getExpireAt()); }
        }
        // IdP 授予的角色不可改：批量追加时命中就明确拒绝，不静默跳过
        java.util.Map<String, String> sources = new java.util.LinkedHashMap<>();
        for (com.wenqu.ai.model.UserRole ur : userRoleMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.wenqu.ai.model.UserRole>()
                        .eq(com.wenqu.ai.model.UserRole::getUid, uid))) {
            sources.put(ur.getRoleCode(), ur.getGrantedBy());
        }

        String targetDept = departmentId;
        Integer targetStatus = status;
        List<String> targetRoles = null;

        if ("setdepartment".equals(action)) {
            if (onlyIfBlank && user.getDepartmentId() != null && !user.getDepartmentId().isBlank()) {
                // 仅填空白：已有部门的成员不动（它本来就不该被改，算成功）
                return;
            }
            if (targetDept == null){ targetDept = ""; }
            // 部门变了但角色不变：把当前手动角色原样带回
            targetRoles = currentManual;
        } else if ("setstatus".equals(action)) {
            if (targetStatus == null){ throw new BizException("缺少目标状态"); }
            if (targetStatus != 0 && targetStatus != 1){ throw new BizException("非法状态"); }
            targetRoles = currentManual;
        } else {
            // addRoles：在现有手动角色上追加
            if (addRoles == null || addRoles.isEmpty()){ throw new BizException("没有要追加的角色"); }
            List<String> next = new ArrayList<>(currentManual);
            for (String code : addRoles) {
                if (code == null || code.isBlank()){ continue; }
                String c = code.trim().toLowerCase();
                String src = sources.get(c);
                if ("idp".equals(src)) {
                    throw new BizException("角色「" + c + "」由 IdP 组映射授予，不可改");
                }
                if (!next.contains(c)){ next.add(c); }
            }
            targetRoles = next;
        }

        updateUserScoped(uid, user.getUsername(), targetDept, targetRoles, targetStatus, currentExpires);
    }

    /**
     * 导出成员名单为 CSV（与列表同一套筛选条件）。
     * <p>写 CSV 的行数上限 {@link #EXPORT_MAX_ROWS}：万级名单一次性导出既慢又没人会打开，
     * 超限时截断并在末尾标注——不能静默只导出一半。
     */
    public long exportMembersCsv(String keyword, String departmentId, Integer status, Boolean locked,
                                  Integer minFail, Integer inactiveDays, Boolean loggedInToday,
                                  String authSource, String roleSource, java.io.Writer w) throws java.io.IOException {
        return exportMembersCsv(keyword, departmentId, status, locked, minFail, inactiveDays, loggedInToday,
                authSource, roleSource, false, w);
    }

    public long exportMembersCsv(String keyword, String departmentId, Integer status, Boolean locked,
                                  Integer minFail, Integer inactiveDays, Boolean loggedInToday,
                                  String authSource, String roleSource, boolean unassigned,
                                  java.io.Writer w) throws java.io.IOException {
        if (com.wenqu.ai.util.RequestUser.superadmin()) {
            final long[] n = new long[1];
            com.wenqu.ai.util.TenantContext.asPlatform(() -> {
                try {
                    n[0] = exportMembersCsvScoped(keyword, departmentId, status, locked, minFail, inactiveDays,
                            loggedInToday, authSource, roleSource, unassigned, w);
                } catch (java.io.IOException e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
            return n[0];
        }
        return exportMembersCsvScoped(keyword, departmentId, status, locked, minFail, inactiveDays,
                loggedInToday, authSource, roleSource, unassigned, w);
    }

    /** 导出行数上限（超出即截断并标注，不静默少导） */
    public static final int EXPORT_MAX_ROWS = 10000;

    private long exportMembersCsvScoped(String keyword, String departmentId, Integer status, Boolean locked,
                                         Integer minFail, Integer inactiveDays, Boolean loggedInToday,
                                         String authSource, String roleSource, boolean unassigned,
                                         java.io.Writer w)
            throws java.io.IOException {
        LambdaQueryWrapper<User> qw = buildMemberQuery(keyword, departmentId, status, locked, minFail,
                inactiveDays, loggedInToday, authSource, roleSource, unassigned);
        qw.orderByDesc(User::getLastLoginTime).orderByAsc(User::getUsername);
        List<User> rows = userMapper.selectList(qw);
        List<String> uids = new ArrayList<>();
        for (User u : rows){ uids.add(u.getUid()); }
        var identities = identityService.mapOfUids(uids);
        var roleRows = userRoleService.roleRowsOfUids(uids);
        // 部门名映射（导出里给名字而不是 id）
        java.util.Map<String, String> deptNames = new java.util.LinkedHashMap<>();
        for (DepartmentVo d : listDepartments()){ deptNames.put(d.id(), d.name()); }

        w.write("登录账号,昵称,部门,角色,角色来源,认证方式,状态,最近登录\n");
        long n = 0;
        for (User u : rows) {
            if (n >= EXPORT_MAX_ROWS) {
                w.write("# 已达导出行数上限 " + EXPORT_MAX_ROWS + " 行，后续记录未导出\n");
                break;
            }
            java.util.Map<String, String> sources = new java.util.LinkedHashMap<>();
            for (com.wenqu.ai.model.UserRole ur : roleRows.getOrDefault(u.getUid(), List.of())) {
                sources.put(ur.getRoleCode(), ur.getGrantedBy());
            }
            List<String> roles = userRoleService.rolesOf(u.getUid());
            StringBuilder roleText = new StringBuilder();
            for (String code : roles) {
                if (roleText.length() > 0){ roleText.append(' '); }
                roleText.append(code);
                String src = sources.get(code);
                if (src != null){ roleText.append('(').append(src).append(')'); }
            }
            StringBuilder authText = new StringBuilder();
            for (var i : identities.getOrDefault(u.getUid(), List.of())) {
                if (authText.length() > 0){ authText.append(' '); }
                authText.append(i.getProviderId());
            }
            if (authText.length() == 0){ authText.append("local"); }
            String dept = u.getDepartmentId() == null || u.getDepartmentId().isBlank()
                    ? "未分配" : deptNames.getOrDefault(u.getDepartmentId(), u.getDepartmentId());
            w.write(csvCell(u.getUid()) + "," + csvCell(u.getUsername()) + "," + csvCell(dept) + ","
                    + csvCell(roleText.toString()) + "," + csvCell(authText.toString()) + ","
                    + csvCell(u.getStatus() != null && u.getStatus() == 0 ? "已禁用" : "启用") + ","
                    + csvCell(u.getLastLoginTime() == null ? "从未登录" : u.getLastLoginTime()
                        .toString().replace('T', ' ')) + "\n");
            n++;
        }
        w.flush();
        return n;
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
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        java.time.LocalDateTime todayStart = java.time.LocalDate.now().atStartOfDay();
        java.time.LocalDateTime inactiveCutoff = now.minusDays(30);

        // 规模与风险：一次聚合算完，不为凑几个数字发六七个请求
        java.util.Map<String, Object> stats = null;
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
    private java.util.Map<String, Long> authSourceCounts() {
        java.util.Map<String, Long> byAuthSource = new java.util.LinkedHashMap<>();
        try {
            byAuthSource.put("local", userMapper.localAccountCount());
            for (java.util.Map<String, Object> row : userMapper.authSourceCounts()) {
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
    private java.util.Map<String, Long> departmentCounts() {
        java.util.Map<String, Long> deptCounts = new java.util.LinkedHashMap<>();
        try {
            for (java.util.Map<String, Object> row : userMapper.departmentMemberCounts()) {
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
    private static long num(java.util.Map<String, Object> row, String key) {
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

    /** 新建用户（必须设置初始密码，否则无法登录；角色须为角色表中启用的角色；落多角色表） */
    public UserCreatedVo createUser(String uid, String username, String departmentId, List<String> roles,
                                    String password) {
        // 成员管理是平台动作：判据与理由见 asPlatformIfSuper 的注释
        User u = asPlatformIfSuper(() -> createUserScoped(uid, username, departmentId, roles, password));
        return new UserCreatedVo(u.getUid(), u.getUsername(), u.getEmail(), u.getDepartmentId(),
                u.getTenantId(), u.getStatus(), u.getLoginFailCount(), u.getLockedUntil(), u.getTokenEpoch(),
                u.getLastLoginTime(), u.getDefaultModel(), u.getMemoryEnabled(), u.getAvatar(),
                u.getMenuPref(), u.getCreateTime(), u.getUpdateTime());
    }

    private User createUserScoped(String uid, String username, String departmentId, List<String> roles,
        String password) {
        String u = normalizeUid(uid);
        // 账号标识是平台级命名空间（判据与后果见 ExternalUserService.ensureUniqueUid 的注释）：
        // 只查本租户会「查无此人」然后撞主键，把一句清楚的提示变成一次 500。
        if (com.wenqu.ai.util.TenantContext.asPlatform(() -> userMapper.selectById(u)) != null) {
            throw new BizException("该登录账号在本平台内已被占用（账号标识跨租户唯一，请换一个）");
        }
        String name = trimOrNull(username);
        if (name != null){ ensureUsernameUnique(name, null); }
        List<String> rs = roles == null || roles.isEmpty() ? List.of("user") : roles.stream()
                .filter(java.util.Objects::nonNull).map(this::normalizeRole).distinct().toList();
        if (rs.isEmpty()){ rs = List.of("user"); }
        ensureDeptExists(departmentId);
        User user = new User();
        user.setUid(u);
        user.setUsername(name);
        user.setDepartmentId(trimOrNull(departmentId));
        user.setStatus(1);
        user.setPasswordHash(authService.hashNewPassword(password));
        user.setLoginFailCount(0);
        userMapper.insert(user);
        for (String r : rs){ userRoleService.grant(u, r, "manual"); }
        audit.record("[AUDIT] 新建用户 uid={} roles={} dept={}", u, rs, user.getDepartmentId());
        return user;
    }

    /**
     * 编辑用户：{@code roles} 为角色集（manual 全量替换，idp 行不动）。
     * <p>{@code roleExpires} = {角色编码 → 到期时刻}，临时授权用（空 Map=全部永久）。
     */
    /** 本人设置通知邮箱（空=清除）。只做基本格式校验，不做邮箱归属验证（本版没有验证码通道）。 */
    public void updateEmail(String uid, String email) {
        if (uid == null || uid.isBlank()){ throw new BizException("未登录"); }
        String e = trimOrNull(email);
        if (e != null && (!e.contains("@") || e.contains(" ") || e.length() > 160)) {
            throw new BizException("邮箱格式不正确");
        }
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        // email 允许清空：MP 默认 NOT_NULL 策略会跳过 null，这里用显式 set
        userMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<User>()
                .eq(User::getUid, uid).set(User::getEmail, e));
        audit.record("[AUDIT] 设置通知邮箱 uid={}", uid);
    }

    public void updateUser(String uid, String username, String departmentId, List<String> roles, Integer status,
                           java.util.Map<String, java.time.LocalDateTime> roleExpires) {
        // 成员管理是平台动作：判据与理由见 asPlatformIfSuper 的注释
        asPlatformIfSuperVoid(() -> updateUserScoped(uid, username, departmentId, roles, status,
                roleExpires == null ? java.util.Map.of() : roleExpires));
    }

    private void updateUserScoped(String uid, String username, String departmentId, List<String> roles, Integer status,
                                  java.util.Map<String, java.time.LocalDateTime> roleExpires) {
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        List<String> normalized = new ArrayList<>();
        if (roles != null) {
            for (String code : roles) {
                if (code == null || code.isBlank()){ continue; }
                String c = code.trim().toLowerCase();
                if (!roleService.existsActive(c)) {
                    throw new BizException("角色「" + c + "」不存在或已停用，请在权限管理中创建或改用其它角色");
                }
                if (!normalized.contains(c)){ normalized.add(c); }
            }
        }
        ensureDeptExists(departmentId);
        if (status != null && status != 0 && status != 1){ throw new BizException("非法状态"); }
        // 最后一名管理员级账号不可降级为普通角色，避免把自己锁死（多角色口径：任一角色为管理员级）
        boolean targetAdmin = normalized.stream().anyMatch(roleService::isAdminCode);
        if (userRoleService.isAdmin(uid) && !targetAdmin && isLastAdminAccount()) {
            throw new BizException("至少保留一名管理员级账号，无法降级最后一名");
        }
        String name = trimOrNull(username);
        if (name != null){ ensureUsernameUnique(name, uid); }
        user.setUsername(name);
        user.setDepartmentId(trimOrNull(departmentId));
        if (status != null){ user.setStatus(status); }
        userMapper.updateById(user);
        // 档案整行被请求侧缓存 60s：改完不逐出，禁用/改角色/改部门要多等一分钟才对新的请求生效
        com.wenqu.ai.config.UserContextInterceptor.evict(uid);
        // 角色全量替换写多角色表（granted_by='manual' 行；idp 行不动——IdP 权威）
        userRoleService.setManualRoles(uid, normalized, roleExpires);
    }

    public void deleteUser(String uid) {
        // 成员管理是平台动作：判据与理由见 asPlatformIfSuper 的注释
        asPlatformIfSuperVoid(() -> deleteUserScoped(uid));
    }

    private void deleteUserScoped(String uid) {
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        if (userRoleService.isAdmin(uid) && isLastAdminAccount()) {
            throw new BizException("至少保留一名管理员级账号，无法删除最后一名");
        }
        userMapper.deleteById(uid);
        com.wenqu.ai.config.UserContextInterceptor.evict(uid);
        // 级联清理角色/外部身份绑定（多角色与统一身份模型的归属行，不清理会在重建同名 uid 时继承旧授权）
        userRoleService.removeAll(uid);
        identityService.unbindAll(uid);
        // 记忆是用户资产，删人不能只删库行：MEMORY.md 与日账都在 user-data/agentscope/{uid} 下。
        // 清理失败只告警（账号已经删了），但必须显形——静默留下无主记忆会让下一个同名 uid 继承旧数据。
        try {
            memoryService.clearAll(uid);
        } catch (Exception e) {
            log.error("[MEMORY] 删除用户后清理记忆失败 uid={}（请手工删除 user-data/agentscope/{}）: {}",
                    uid, uid, e.getMessage());
        }
        audit.record("[AUDIT] 删除用户 uid={}", uid);
    }

    /**
     * 解绑单点登录：清除该账号在统一身份表（{@code c_ai_user_identity}）中的全部外部身份绑定。
     * 解绑后须重新走对应 IdP 登录才能再次绑定。
     */
    public void unbindOidc(String uid) {
        // 成员管理是平台动作：判据与理由见 asPlatformIfSuper 的注释
        asPlatformIfSuperVoid(() -> unbindOidcScoped(uid));
    }

    private void unbindOidcScoped(String uid) {
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        identityService.unbindAll(uid);
        audit.record("[AUDIT] 解绑单点登录（全部源） uid={}", uid);
    }

    /**
     * 逐源解绑：只清除该账号在指定认证源下的外部身份绑定，其他认证源绑定不动。
     * 解绑后须重新走对应认证源登录才能再次绑定。
     */
    public void unbindIdentity(String uid, String providerId) {
        // 成员管理是平台动作：判据与理由见 asPlatformIfSuper 的注释
        asPlatformIfSuperVoid(() -> unbindIdentityScoped(uid, providerId));
    }

    private void unbindIdentityScoped(String uid, String providerId) {
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        if (identityService.findOf(uid, providerId) == null){ throw new BizException("该账号在此认证源下没有绑定"); }
        identityService.unbind(uid, providerId);
        audit.record("[AUDIT] 逐源解绑身份 uid={} provider={}", uid, providerId);
    }

    // ==================== 个人偏好（个人设置） ====================

    /**
     * 个人偏好读取：个人默认聊天模型（引用，空=未设默认）+ 可用聊天模型清单。
     * 个人偏好不含重排/视觉模型（重排归知识库检索设置；聊天图片理解只看模型能力位）。
     */
    public UserPreferenceVo getPreference(String uid, String role) {
        User u = userMapper.selectById(uid);
        String defaultModel = u == null ? null : u.getDefaultModel();
        // 个人默认模型是否还能用（停用供应商 / 从模型列表移除之后，这一列不会自己变）：
        // 界面上「进入系统就知道」，而不是每轮撞一次上游报错
        String issue = defaultModel == null || defaultModel.isBlank() ? ""
                : modelRegistryService.issueText(modelRegistryService
                        .referenceUsability(defaultModel, uid, role).issue());
        return new UserPreferenceVo(
                defaultModel,
                issue,
                // 用户级长期记忆开关（null=历史行缺省，视为开）：个人设置「长期记忆」页开关数据源
                u == null || !Integer.valueOf(0).equals(u.getMemoryEnabled()),
                modelRegistryService.available(ModelRegistryService.TYPE_CHAT, uid, role));
    }

    /**
     * 设置个人偏好（多槽位，字段缺省(null)=不修改，空串=清除）：
     * 个人默认模型校验引用有效、对本人可用（平台级 + 自己登记的个人级）、且登记类型与槽位一致（防选到不可用模型）。
     * memoryEnabled=用户级长期记忆自动提炼开关（Boolean，null=不修改）。
     * 向量不提供个人默认（向量空间与索引一一对应，归知识库）；重排/视觉也不提供个人默认
     * （重排归知识库检索设置；聊天图片理解只看模型能力位，见 ChatService）。
     */
    public void setPreference(String uid, String chatRef, Boolean memoryEnabled) {
        User u = userMapper.selectById(uid);
        if (u == null){ throw new BizException("用户不存在"); }
        String role = userRoleService.primaryRole(uid);
        if (chatRef != null) {
            String v = chatRef.trim();
            validateDefaultModel(v, ModelRegistryService.TYPE_CHAT, "聊天", uid, role);
            u.setDefaultModel(v.isEmpty() ? null : v);
        }
        if (memoryEnabled != null) {
            u.setMemoryEnabled(Boolean.TRUE.equals(memoryEnabled) ? 1 : 0);
        }
        userMapper.updateById(u);
        audit.record("[AUDIT] 个人偏好已更新 uid={} chat={} memoryEnabled={}", uid,
                chatRef == null ? "(未改)" : chatRef.isBlank() ? "(清空)" : chatRef,
                memoryEnabled == null ? "(未改)" : memoryEnabled);
    }

    /**
     * 本人的「自动提炼记忆」是否开着（null=历史行缺省，视为开）。
     * <p>框架引擎按它决定这一路的 {@code MemoryConfig.flushTrigger}：关掉的只是每轮收尾的提炼，
     * 已沉淀的 {@code MEMORY.md} 照常注入——与个人设置里那句「仅关生成，不关注入」一致。
     */
    public boolean memoryFlushEnabled(String uid) {
        User u = uid == null || uid.isBlank() ? null : userMapper.selectById(uid);
        return u == null || !Integer.valueOf(0).equals(u.getMemoryEnabled());
    }

    /**
     * 本人修改个人资料：username/avatar 各自缺省(null)=不修改；avatar 空串=清除头像（回落昵称首字）。
     * 昵称校验唯一性；头像写入走 setAvatar（含旧上传图清理、取值合法性校验）。
     */
    public void updateOwnProfile(String uid, String username, String avatar) {
        if (uid == null || uid.isBlank()){ throw new BizException("未登录"); }
        if (userMapper.selectById(uid) == null){ throw new BizException("用户不存在"); }
        if (username != null) {
            String name = normalizeName(username, "昵称");
            ensureUsernameUnique(name, uid);
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getUid, uid).set(User::getUsername, name));
            audit.record("[AUDIT] 用户修改昵称 uid={} username={}", uid, name);
        }
        if (avatar != null) {
            setAvatar(uid, avatar);
        }
    }

    /**
     * 设置头像（本人）：avatar 语义——null=不修改；""=清除（回落昵称首字）；
     * 以 /ai/images/avatar/ 开头=上传图片 URL；其余=emoji 字符（原样存库，前端渲染为表情块）。
     * 旧头像是上传图片且被替换/清除时删除磁盘文件，避免孤儿文件累积。
     */
    public String setAvatar(String uid, String avatar) {
        User u = userMapper.selectById(uid);
        if (u == null){ throw new BizException("用户不存在"); }
        if (avatar == null){ return u.getAvatar(); }// 不修改// 不修改
        String next = avatar.trim().isEmpty() ? null : resolveAvatarValue(avatar.trim());
        String prev = u.getAvatar();
        if (prev != null && prev.startsWith(AVATAR_URL_PREFIX) && !prev.equals(next)) {
            deleteAvatarFile(prev);
        }
        // 非 Lambda 的 UpdateWrapper.set(String,Object) 含 null → 清空（null）能真正落库，
        // 而 LambdaUpdateWrapper.set(SFunction,..) 会按 NOT_NULL 策略跳过 null 导致清空失效
        userMapper.update(null, new UpdateWrapper<User>()
                .eq("uid", uid).set("avatar", (Object) next));
        audit.record("[AUDIT] 用户头像已更新 uid={} avatar={}", uid, next == null ? "(清空)" : next);
        return next;
    }

    /** 校验头像取值合法：上传 URL 必须是我们生成的 /ai/images/avatar/ 路径（防任意 URL / 路径穿越）；emoji 原样存 */
    private String resolveAvatarValue(String a) {
        if (a.startsWith("/")) {
            if (!a.matches("^/ai/images/avatar/[A-Za-z0-9._-]+\\.(?i)(png|jpe?g|gif|webp)$")) {
                throw new BizException("头像图片地址无效");
            }
            return a;
        }
        if (a.length() > 64){ throw new BizException("头像内容过长"); }
        return a;
    }

    /** 上传头像图片（本人）：校验类型/大小/魔数 → 落盘 images/avatar/ → 写入用户头像（含旧文件清理），返回访问 URL */
    public String uploadAvatar(String uid, MultipartFile file) {
        if (uid == null || uid.isBlank()){ throw new BizException("未登录"); }
        if (file == null || file.isEmpty()){ throw new BizException("请选择图片"); }
        if (file.getSize() > 2L * 1024 * 1024){ throw new BizException("头像图片不能超过 2MB"); }
        String ext = switch (file.getContentType() == null ? "" : file.getContentType()) {
            case "image/png" -> "png";
            case "image/jpeg" -> "jpg";
            case "image/gif" -> "gif";
            case "image/webp" -> "webp";
            default -> "";
        };
        if (ext.isEmpty()){ throw new BizException("仅支持 PNG/JPEG/GIF/WebP 图片"); }
        byte[] bytes = readUploadBytes(file);
        if (!isImageBytes(bytes)){ throw new BizException("文件不是有效图片"); }
        Path dir = Paths.get(properties.getImages().getDir(), "images", "avatar");
        try { Files.createDirectories(dir);
        } catch (IOException e) { throw new BizException("头像存储目录创建失败");
        }
        String name = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        try { Files.write(dir.resolve(name), bytes);
        } catch (IOException e) { throw new BizException("头像保存失败");
        }
        return setAvatar(uid, AVATAR_URL_PREFIX + name);
    }

    private byte[] readUploadBytes(MultipartFile f) {
        try { return f.getBytes();
        } catch (IOException e) { throw new BizException("读取上传文件失败");
        }
    }

    /** 魔数校验：仅接受常见图片格式（防把非图片当图片存） */
    private boolean isImageBytes(byte[] b) {
        if (b == null || b.length < 12){ return false; }
        if (b[0] == (byte) 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47){ return true; }// PNG// PNG
        if (b[0] == (byte) 0xFF && b[1] == 0xD8 && b[2] == 0xFF){ return true; }// JPEG// JPEG
        if (b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x38){ return true; }// GIF// GIF
        if (b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46
                && b[8] == 0x57 && b[9] == 0x45 && b[10] == 0x42 && b[11] == 0x50) { return true; } // WEBP
        return false;
    }

    /** 按存储 URL 删除头像文件（URL 形如 /ai/images/avatar/{name}）；失败仅告警不阻断 */
    private void deleteAvatarFile(String url) {
        try {
            String name = url.substring(AVATAR_URL_PREFIX.length());
            Files.deleteIfExists(Paths.get(properties.getImages().getDir(), "images", "avatar", name));
        } catch (Exception e) {
            log.warn("[WARN] 删除旧头像文件失败: {} ({})", url, e.getMessage());
        }
    }

    /** 校验个人默认模型引用：存在、对本人可用、且登记类型与槽位一致（未登记类型放行——遗留手填名兼容；期望 vision 时放宽——vision/omni 或具备图片理解能力的模型均通过） */
    private void validateDefaultModel(String ref, String expectedType, String label, String uid, String role) {
        if (ref.isEmpty()){ return; }
        // 归属校验：引用他人登记的个人级供应商一律拒绝（该 Key 属于别人）
        modelRegistryService.assertUsable(ref, uid, role);
        if (modelRegistryService.resolveReference(ref) == null) {
            throw new BizException("默认模型无效或已被删除，请重新选择");
        }
        if (!modelRegistryService.referenceMatchesType(ref, expectedType)) {
            String type = modelRegistryService.referenceType(ref);
            throw new BizException("个人默认" + label + "模型需为" + label + "类型（当前所选为 " + type + " 类型）");
        }
    }

    // ==================== 校验工具 ====================

    private static String normalizeName(String name, String label) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()){ throw new BizException(label + "不能为空"); }
        if (n.length() > NAME_MAX){ throw new BizException(label + "过长（最多 " + NAME_MAX + " 字）"); }
        return n;
    }

    private static String normalizeUid(String uid) {
        String u = uid == null ? "" : uid.trim();
        if (u.isEmpty()){ throw new BizException("登录账号不能为空"); }
        if (com.wenqu.ai.util.RequestUser.SYSTEM.equalsIgnoreCase(u)) {
            throw new BizException("system 是平台保留标识，不能作为登录账号");
        }
        if (!u.matches(UID_PATTERN)){ throw new BizException("登录账号含非法字符（仅允许字母/数字/_@.-）"); }
        if (u.length() > 64){ throw new BizException("登录账号过长"); }
        return u;
    }

    /** 角色校验（RBAC）：须为角色表中启用的角色（内置三角色由种子兜底恒存在） */
    private String normalizeRole(String role) {
        String r = (role == null || role.isBlank()) ? "user" : role.trim().toLowerCase();
        if (!roleService.existsActive(r)){ throw new BizException("角色不存在或已停用（请先在权限管理中创建）"); }
        return r;
    }

    /** 部门父级校验：存在性 + 环检测（父不能是自己或自己的后代；深度硬上限防脏数据成环） */
    private String validateDeptParent(String parentId, String selfId) {
        String p = trimOrNull(parentId);
        if (p == null){ return null; }
        if (p.equals(selfId)){ throw new BizException("父部门不能是自己"); }
        if (departmentMapper.selectById(p) == null){ throw new BizException("指定的父部门不存在"); }
        String cursor = p;
        for (int i = 0; i < 50 && cursor != null; i++) {
            if (cursor.equals(selfId)){ throw new BizException("父部门不能是其自身的后代（会成环）"); }
            Department cur = departmentMapper.selectById(cursor);
            cursor = cur == null ? null : cur.getParentId();
        }
        return p;
    }

    private void ensureDeptNameUnique(String name, String excludeId) {
        LambdaQueryWrapper<Department> q = new LambdaQueryWrapper<Department>().eq(Department::getName, name);
        if (excludeId != null){ q.ne(Department::getId, excludeId); }
        Long c = departmentMapper.selectCount(q);
        if (c != null && c > 0){ throw new BizException("部门名称已存在"); }
    }

    /** 昵称全库唯一（仅展示用，不参与登录） */
    private void ensureUsernameUnique(String username, String excludeUid) {
        LambdaQueryWrapper<User> q = new LambdaQueryWrapper<User>().eq(User::getUsername, username);
        if (excludeUid != null){ q.ne(User::getUid, excludeUid); }
        Long c = userMapper.selectCount(q);
        if (c != null && c > 0){ throw new BizException("昵称已被占用"); }
    }

    private void ensureDeptExists(String departmentId) {
        String d = trimOrNull(departmentId);
        if (d == null){ return; }
        if (departmentMapper.selectById(d) == null){ throw new BizException("指定部门不存在"); }
    }

    /** 是否仅剩这一名管理员级账号（多角色口径：持有任一管理员级角色的用户数 ≤1） */
    private boolean isLastAdminAccount() {
        return userRoleService.isLastAdminAccount();
    }

    private static String trimOrNull(String s) {
        if (s == null){ return null; }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
