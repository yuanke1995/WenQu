package com.wenqu.ai.service.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.DepartmentMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserRoleMapper;
import com.wenqu.ai.memory.MemoryService;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.vo.user.UserBatchFailureVo;
import com.wenqu.ai.vo.user.UserBatchVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.auth.AuthService;
import com.wenqu.ai.service.auth.IdentityService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * 成员管理的写路径：新建/编辑/删除用户、批量操作、邮箱与身份解绑。
 *
 * <p>从 {@link OrgService} 拆出；成员管理类写操作在 superadmin 下统一走平台视图。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrgMemberWriteService {

    private final UserMapper userMapper;
    private final DepartmentMapper departmentMapper;
    private final AuthService authService;
    private final RoleService roleService;
    private final UserRoleService userRoleService;
    private final UserRoleMapper userRoleMapper;
    private final IdentityService identityService;
    private final MemoryService memoryService;
    private final AuditService audit;

    /** 新建用户（必须设置初始密码，否则无法登录；角色须为角色表中启用的角色；落多角色表） */
    public User createUser(String uid, String username, String departmentId, List<String> roles,
                           String password) {
        // 成员管理是平台动作：判据与理由见 asPlatformIfSuper 的注释
        return asPlatformIfSuper(() -> createUserScoped(uid, username, departmentId, roles, password));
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
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getUid, uid).set(User::getEmail, e));
        audit.record("[AUDIT] 设置通知邮箱 uid={}", uid);
    }

    public void updateUser(OrgService.UserUpdate u) {
        // 成员管理是平台动作：判据与理由见 asPlatformIfSuper 的注释
        asPlatformIfSuperVoid(() -> updateUserScoped(u));
    }

    private void updateUserScoped(OrgService.UserUpdate u) {
        String uid = u.uid();
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        List<String> normalized = normalizeRoles(u.roles());
        ensureDeptExists(u.departmentId());
        validateStatus(u.status());
        ensureNotLastAdminDemoted(uid, normalized);
        String name = trimOrNull(u.username());
        if (name != null){ ensureUsernameUnique(name, uid); }
        user.setUsername(name);
        user.setDepartmentId(trimOrNull(u.departmentId()));
        if (u.status() != null){ user.setStatus(u.status()); }
        userMapper.updateById(user);
        // 档案整行被请求侧缓存 60s：改完不逐出，禁用/改角色/改部门要多等一分钟才对新的请求生效
        com.wenqu.ai.config.UserContextInterceptor.evict(uid);
        // 角色全量替换写多角色表（granted_by='manual' 行；idp 行不动——IdP 权威）
        userRoleService.setManualRoles(uid, normalized, u.roleExpires());
    }

    private List<String> normalizeRoles(List<String> roles) {
        List<String> normalized = new ArrayList<>();
        if (roles == null) {
            return normalized;
        }
        for (String code : roles) {
            if (code == null || code.isBlank()){ continue; }
            String c = code.trim().toLowerCase();
            if (!roleService.existsActive(c)) {
                throw new BizException("角色「" + c + "」不存在或已停用，请在权限管理中创建或改用其它角色");
            }
            if (!normalized.contains(c)){ normalized.add(c); }
        }
        return normalized;
    }

    private static void validateStatus(Integer status) {
        if (status != null && status != 0 && status != 1){ throw new BizException("非法状态"); }
    }

    private void ensureNotLastAdminDemoted(String uid, List<String> normalized) {
        // 最后一名管理员级账号不可降级为普通角色，避免把自己锁死（多角色口径：任一角色为管理员级）
        boolean targetAdmin = normalized.stream().anyMatch(roleService::isAdminCode);
        if (userRoleService.isAdmin(uid) && !targetAdmin && isLastAdminAccount()) {
            throw new BizException("至少保留一名管理员级账号，无法降级最后一名");
        }
    }

    /** 批量操作成员（成员管理页批量条用）。 */
    public UserBatchVo batchUsers(List<String> uids, OrgService.BatchOp op) {
        String action = op.action();
        String departmentId = op.departmentId();
        List<String> addRoles = op.addRoles();
        Integer status = op.status();
        boolean onlyIfBlank = op.onlyIfBlank();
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
                applyBatchOne(uid.trim(), op);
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
    private void applyBatchOne(String uid, OrgService.BatchOp op) {
        String action = op.action() == null ? "" : op.action().trim().toLowerCase();
        if (!"setdepartment".equals(action) && !"addroles".equals(action) && !"setstatus".equals(action)) {
            throw new BizException("不支持的批量操作：" + action);
        }
        User user = userMapper.selectById(uid);
        if (user == null){ throw new BizException("用户不存在"); }
        // 当前手动角色与其到期时刻（编辑弹窗的 roleExpires 口径：只有手动行可改）
        Map<String, LocalDateTime> currentExpires = new LinkedHashMap<>();
        List<String> currentManual = new ArrayList<>();
        loadManualRoles(uid, currentManual, currentExpires);
        // IdP 授予的角色不可改：批量追加时命中就明确拒绝，不静默跳过
        Map<String, String> sources = roleSources(uid);

        String targetDept = op.departmentId();
        Integer targetStatus = op.status();
        List<String> targetRoles;
        if ("setdepartment".equals(action)) {
            if (op.onlyIfBlank() && hasDepartment(user)) {
                // 仅填空白：已有部门的成员不动（它本来就不该被改，算成功）
                return;
            }
            if (targetDept == null){ targetDept = ""; }
            // 部门变了但角色不变：把当前手动角色原样带回
            targetRoles = currentManual;
        } else if ("setstatus".equals(action)) {
            validateTargetStatus(targetStatus);
            targetRoles = currentManual;
        } else {
            targetRoles = appendRoles(op.addRoles(), currentManual, sources);
        }
        updateUserScoped(new OrgService.UserUpdate(uid, user.getUsername(), targetDept, targetRoles, targetStatus,
                currentExpires));
    }

    private void loadManualRoles(String uid, List<String> currentManual,
                                 Map<String, LocalDateTime> currentExpires) {
        for (var ur : userRoleMapper.selectList(
                new LambdaQueryWrapper<UserRole>()
                        .eq(UserRole::getUid, uid)
                        .eq(UserRole::getGrantedBy, "manual"))) {
            currentManual.add(ur.getRoleCode());
            if (ur.getExpireAt() != null){ currentExpires.put(ur.getRoleCode(), ur.getExpireAt()); }
        }
    }

    private Map<String, String> roleSources(String uid) {
        Map<String, String> sources = new LinkedHashMap<>();
        for (var ur : userRoleMapper.selectList(
                new LambdaQueryWrapper<UserRole>()
                        .eq(UserRole::getUid, uid))) {
            sources.put(ur.getRoleCode(), ur.getGrantedBy());
        }
        return sources;
    }

    private static boolean hasDepartment(User user) {
        return user.getDepartmentId() != null && !user.getDepartmentId().isBlank();
    }

    private static void validateTargetStatus(Integer targetStatus) {
        if (targetStatus == null){ throw new BizException("缺少目标状态"); }
        if (targetStatus != 0 && targetStatus != 1){ throw new BizException("非法状态"); }
    }

    private List<String> appendRoles(List<String> addRoles, List<String> currentManual,
                                     Map<String, String> sources) {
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
        return next;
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

    private <T> T asPlatformIfSuper(java.util.function.Supplier<T> body) {
        return com.wenqu.ai.util.TenantContext.asPlatformIfSuper(body);
    }

    private void asPlatformIfSuperVoid(Runnable body) {
        com.wenqu.ai.util.TenantContext.asPlatformIfSuper(body);
    }

    private static String normalizeUid(String uid) {
        String u = uid == null ? "" : uid.trim();
        if (u.isEmpty()){ throw new BizException("登录账号不能为空"); }
        if (com.wenqu.ai.util.RequestUser.SYSTEM.equalsIgnoreCase(u)) {
            throw new BizException("system 是平台保留标识，不能作为登录账号");
        }
        if (!u.matches("[A-Za-z0-9_@.\\-]+")) {
            throw new BizException("登录账号含非法字符（仅允许字母/数字/_@.-）");
        }
        if (u.length() > 64){ throw new BizException("登录账号过长"); }
        return u;
    }

    /** 角色校验（RBAC）：须为角色表中启用的角色（内置三角色由种子兜底恒存在） */
    private String normalizeRole(String role) {
        String r = (role == null || role.isBlank()) ? "user" : role.trim().toLowerCase();
        if (!roleService.existsActive(r)){ throw new BizException("角色不存在或已停用（请先在权限管理中创建）"); }
        return r;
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
