package com.wenqu.ai.service.org;

import com.wenqu.ai.model.Role;
import com.wenqu.ai.model.RoleDataScope;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.vo.rbac.PermissionCatalogVo;
import com.wenqu.ai.vo.rbac.RoleDataScopeVo;
import com.wenqu.ai.vo.rbac.RoleMemberVo;
import com.wenqu.ai.vo.rbac.RoleOptionVo;
import com.wenqu.ai.vo.rbac.RoleVo;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 角色列表、成员与数据范围的只读查询（从 {@link RoleService} 抽出）。
 */
final class RoleQuerySupport {

    private RoleQuerySupport() {
    }

    /** 角色列表（内置在前，其余按编码排序；平台视图混排多租户时带 tenantId 供前端标注） */
    static List<RoleVo> list(RoleService service) {
        List<Role> out = service.roleMapper().selectList(new LambdaQueryWrapper<Role>()
                .orderByDesc(Role::getBuiltin)
                .orderByAsc(Role::getCode));
        Map<String, String> codeTenant = tenantByCode(service);
        return out.stream().map(r -> roleVo(r, codeTenant.get(r.getCode()))).toList();
    }

    /** code → tenant_id（平台视图跨租户标注用；读取失败按空映射处理，不影响主表）。 */
    private static Map<String, String> tenantByCode(RoleService service) {
        Map<String, String> codeTenant = new LinkedHashMap<>();
        try {
            for (Map<String, Object> row : roleTenantRows(service)) {
                codeTenant.put(String.valueOf(row.get("code")), String.valueOf(row.get("tenant_id")));
            }
        } catch (Exception ignored) {
            // 展示字段填充失败不影响主表
        }
        return codeTenant;
    }

    /** 角色实体 → 视图（tenantId 只在平台视图跨租户时有值）。 */
    private static RoleVo roleVo(Role r, String tenantId) {
        return new RoleVo(r.getCode(), r.getName(), r.getDescription(), r.getAdminFlag(), r.getBuiltin(),
                r.getStatus(), r.getCreateTime(), tenantId, r.getUpdateTime());
    }

    /** code → tenant_id 全量映射（平台视图跨租户标注，范围由主查询圈定） */
    private static List<Map<String, Object>> roleTenantRows(RoleService service) {
        return com.wenqu.ai.util.TenantContext.asPlatform(service.roleMapper()::codeTenantRows);
    }

    /** 角色下拉选项（用户建档用：仅启用角色，含内置） */
    static List<RoleOptionVo> options(RoleService service) {
        List<RoleOptionVo> out = new ArrayList<>();
        for (RoleVo r : list(service)) {
            if (r.status() != null && r.status() == 0){ continue; }
            out.add(new RoleOptionVo(r.code(), r.name(), r.adminFlag(), r.builtin()));
        }
        return out;
    }

    static Role get(RoleService service, String code) {
        return RoleSnapshotCache.roles(service).get(code);
    }

    /** 各角色成员数（角色列表出参用；一次全量，表小） */
    static Map<String, Long> memberCountsByRole(RoleService service) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (UserRole ur : service.userRoleMapper().selectList(RoleCommandSupport.activeRoleRows())) {
            out.merge(ur.getRoleCode(), 1L, Long::sum);
        }
        return out;
    }

    /** 角色成员清单（谁挂着这个角色；granted_by 区分手动/IdP 授予） */
    static List<RoleMemberVo> membersOfRole(RoleService service, String code) {
        List<RoleMemberVo> out = new ArrayList<>();
        for (UserRole ur : service.userRoleMapper().selectList(
                RoleCommandSupport.activeRoleRows().eq(UserRole::getRoleCode, code))) {
            User u = service.userMapper().selectById(ur.getUid());
            // 用户已删但角色行残留：username/status 为 null（脏数据显形）
            out.add(new RoleMemberVo(ur.getUid(), ur.getGrantedBy(),
                    u == null ? null : u.getUsername(), u == null ? null : u.getStatus()));
        }
        return out;
    }

    /** 授权点 → 绑定角色清单全量映射（接口页「已授权角色」列用，D-1） */
    static Map<String, List<String>> rolesByPermission(RoleService service) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (RoleVo role : list(service)) {
            RoleService.RolePermBinding b = RoleSnapshotCache.permBindingOf(service, role.code());
            if (b == null){ continue; }
            for (String perm : b.allows()) {
                out.computeIfAbsent(perm, k -> new ArrayList<>()).add(role.code());
            }
        }
        return out;
    }

    /** 菜单 → 可见角色清单（菜单页「可见角色」列用；只读反查，不参与鉴权） */
    static Map<String, List<String>> rolesByMenu(RoleService service) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map<String, Object> row : service.roleMenuMapper().allBindings()) {
            String role = String.valueOf(row.get("roleCode"));
            String menu = String.valueOf(row.get("menuId"));
            out.computeIfAbsent(menu, k -> new ArrayList<>()).add(role);
        }
        out.values().forEach(list -> list.sort(String::compareTo));
        return out;
    }

    /** 某角色的数据范围（无行=own，谁建归谁） */
    static RoleDataScopeVo dataScopeOf(RoleService service, String code) {
        RoleDataScope ds = service.roleDataScopeMapper().selectById(code);
        if (ds == null){ return new RoleDataScopeVo(code, "own", null, null, null); }
        return new RoleDataScopeVo(ds.getRoleCode(), ds.getScopeType(), ds.getDepartmentId(),
                ds.getCreateTime(), ds.getUpdateTime());
    }

    /** 授权点目录（权限页分组展示；事实源在代码注解，此处只读） */
    static List<PermissionCatalogVo> permissionCatalog(RoleService service) {
        List<PermissionCatalogVo> out = new ArrayList<>();
        for (Map<String, Object> row : service.permissionCatalogMapper().listAll()) {
            out.add(new PermissionCatalogVo(
                    row.get("code") == null ? null : String.valueOf(row.get("code")),
                    row.get("name") == null ? null : String.valueOf(row.get("name")),
                    row.get("module") == null ? null : String.valueOf(row.get("module")),
                    row.get("readonly") instanceof Number n ? n.intValue() : null,
                    row.get("createTime") instanceof LocalDateTime t ? t : null));
        }
        return out;
    }
}
