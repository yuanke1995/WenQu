package com.wenqu.ai.service.org;

import com.wenqu.ai.model.Role;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 角色授权点判定（从 {@link RoleService} 抽出）：全局 deny 压过一切、管理员级展开、allow 并集。
 */
final class RoleAccessJudge {

    /** 内置管理员级角色编码（硬编码直通，不依赖种子数据是否就绪） */
    private static final Set<String> BUILTIN_ADMIN = Set.of("superadmin", "admin");

    private RoleAccessJudge() {
    }

    static boolean canAccessAny(RoleService service, Collection<String> roles, String method, String path) {
        if (roles == null || roles.isEmpty() || method == null || path == null){ return false; }
        String perm = RoleSnapshotCache.permissionOfEndpoint(service, method, path);
        if (perm == null){ return hasAdminLevel(service, roles); }
        return judgePermission(service, roles, perm);
    }

    /** 管理员级展开（B1）：admin_flag=1 / 内置管理员 ⇒ 全量 allow，仍受全局 deny 约束（D5/D3） */
    private static boolean hasAdminLevel(RoleService service, Collection<String> roles) {
        for (String role : roles) {
            if (isAdminCode(service, role)){ return true; }
        }
        return false;
    }

    /**
     * 授权点判定公共核：先收集<b>全部角色</b>（含管理员级角色自己挂的 deny——「只读管理员」
     * 正是 admin_flag 角色 + deny 写类授权点，先跳过它就收不到 deny 了）的全局 deny，
     * 再做管理员级展开与 allow 并集。
     */
    private static boolean judgePermission(RoleService service, Collection<String> roles, String perm) {
        RoleSnapshotCache.snap(service);
        Set<String> globalDenies = new HashSet<>();
        List<RoleService.RolePermBinding> bindings = new ArrayList<>();
        boolean admin = false;
        for (String role : roles) {
            RoleService.RolePermBinding b = RoleSnapshotCache.permBindingOf(service, role);
            if (b == null){ continue; }
            if (isAdminCode(service, role)){ admin = true; }
            bindings.add(b);
            for (Map.Entry<String, Boolean> d : b.denies().entrySet()) {
                if (!Boolean.TRUE.equals(d.getValue())){ globalDenies.add(d.getKey()); }
            }
        }
        if (globalDenies.contains(perm)){ return false; }
        if (admin){ return true; }
        for (RoleService.RolePermBinding b : bindings) {
            if (!b.allows().contains(perm)){ continue; }
            if (Boolean.TRUE.equals(b.denies().get(perm))){ continue; }
            return true;
        }
        return false;
    }

    /**
     * 授权点直查（控制器内 adminGuard.isAdmin() 的替代判定入口）。
     * 语义与端点判定一致：全局 deny 压过一切；管理员级 = 全量 allow（仍受 deny）；
     * 其余角色按 allow 并集（exempt deny 只压本角色）。
     */
    static boolean hasPermission(RoleService service, Collection<String> roles, String permission) {
        if (roles == null || roles.isEmpty() || permission == null || permission.isBlank()){ return false; }
        return judgePermission(service, roles, permission.trim());
    }

    /** 某角色的 allow 授权点集（权限页回显 / 反查用） */
    static List<String> allowPermissionsOfRole(RoleService service, String role) {
        RoleService.RolePermBinding b = RoleSnapshotCache.permBindingOf(service, role);
        return b == null ? List.of() : List.copyOf(b.allows());
    }

    /**
     * 用户的「有效授权点」视图（D-3）：各角色 allow 并集 − 全局 deny；
     * 管理员级返回 admin 标记 + 全局 deny 清单（B1 降级后管理员不再万能，deny 要显形）。
     */
    static RoleService.EffectivePermissions effectivePermissionsOfUser(
            RoleService service, Collection<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return new RoleService.EffectivePermissions(List.of(), List.of());
        }
        Set<String> globalDenies = new HashSet<>();
        Set<String> allows = new LinkedHashSet<>();
        boolean admin = false;
        for (String role : roles) {
            RoleService.RolePermBinding b = RoleSnapshotCache.permBindingOf(service, role);
            if (b == null){ continue; }
            if (isAdminCode(service, role)){ admin = true; }
            allows.addAll(b.allows());
            for (Map.Entry<String, Boolean> d : b.denies().entrySet()) {
                if (!Boolean.TRUE.equals(d.getValue())){ globalDenies.add(d.getKey()); }
            }
        }
        if (admin) {
            // B1 降级口径：管理员级 = 全量 allow − 全局 deny；deny 清单显形供排查
            return new RoleService.EffectivePermissions(
                    List.of("(admin:all-allow)"), List.copyOf(globalDenies));
        }
        allows.removeAll(globalDenies);
        return new RoleService.EffectivePermissions(List.copyOf(allows), List.copyOf(globalDenies));
    }

    /**
     * 是否管理员级角色：内置 superadmin/admin 恒真；
     * 自定义角色需 {@code admin_flag=1} 且 {@code status=1}；角色不存在/停用 → false（fail-closed）。
     */
    static boolean isAdminCode(RoleService service, String role) {
        if (role == null || role.isBlank()){ return false; }
        if (BUILTIN_ADMIN.contains(role)){ return true; }
        Role r = RoleSnapshotCache.roles(service).get(role);
        return r != null && r.getAdminFlag() != null && r.getAdminFlag() == 1
                && (r.getStatus() == null || r.getStatus() == 1);
    }

    /** 角色集合中任一为管理员级（多角色并集判定：并集放大权限） */
    static boolean isAdminAny(RoleService service, Collection<String> roles) {
        if (roles == null || roles.isEmpty()){ return false; }
        for (String r : roles) {
            if (isAdminCode(service, r)){ return true; }
        }
        return false;
    }

    /** 角色是否存在且启用（OrgService 用户建档校验用；内置角色恒存在——种子兜底） */
    static boolean existsActive(RoleService service, String role) {
        if (role == null || role.isBlank()){ return false; }
        if (BUILTIN_ADMIN.contains(role) || "user".equals(role)){ return true; }
        Role r = RoleSnapshotCache.roles(service).get(role);
        return r != null && (r.getStatus() == null || r.getStatus() == 1);
    }

    /** 管理员级角色编码全集（内置 superadmin/admin + 自定义 admin_flag=1；锁死保护用） */
    static List<String> adminCodes(RoleService service) {
        List<String> out = new ArrayList<>(BUILTIN_ADMIN);
        for (Role r : RoleSnapshotCache.roles(service).values()) {
            if (r.getAdminFlag() != null && r.getAdminFlag() == 1){ out.add(r.getCode()); }
        }
        return out;
    }
}
