package com.wenqu.ai.service.roleapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.RoleDataScopeRequest;
import com.wenqu.ai.dto.RoleDeniesRequest;
import com.wenqu.ai.dto.RolePermissionsRequest;
import com.wenqu.ai.dto.RoleSaveRequest;
import com.wenqu.ai.model.Role;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.service.RoleService;
import com.wenqu.ai.service.UserRoleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 角色 CRUD、权限绑定、数据范围与成员/授权点聚合编排。 */
@Service
@RequiredArgsConstructor
public class RoleWebService {

    private final RoleService roleService;
    private final UserRoleService userRoleService;

    public ResultJson list() {
        return ResultJson.ok(roleService.list());
    }

    public ResultJson options() {
        return ResultJson.ok(roleService.options());
    }

    public ResultJson create(RoleSaveRequest body) {
        return ResultJson.ok(roleService.create(str(body == null ? null : body.getCode()),
                str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                intOrNull(body == null ? null : body.getAdminFlag())), "已创建");
    }

    public ResultJson update(String code, RoleSaveRequest body) {
        roleService.update(code, str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                intOrNull(body == null ? null : body.getAdminFlag()),
                intOrNull(body == null ? null : body.getStatus()));
        return ResultJson.ok("已保存");
    }

    public ResultJson delete(String code) {
        roleService.delete(code);
        return ResultJson.ok("已删除");
    }

    public ResultJson permissions(String code) {
        Role r = roleService.get(code);
        if (r == null) return ResultJson.error("角色不存在");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("menuIds", roleService.menuIdsOf(code));
        out.put("permissions", roleService.allowPermissionsOfRole(code));
        out.put("denies", roleService.denyRulesOfRole(code));
        return ResultJson.ok(out);
    }

    public ResultJson permissionCatalog() {
        return ResultJson.ok(roleService.permissionCatalog());
    }

    public ResultJson savePermissions(String code, RolePermissionsRequest body) {
        roleService.savePermissionPoints(code,
                idList(body == null ? null : body.getMenuIds()),
                idList(body == null ? null : body.getPermissions()),
                idMapList(body == null ? null : body.getDenies()));
        return ResultJson.ok("权限已保存");
    }

    public ResultJson expiring(Integer days) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (UserRole r : userRoleService.expiringWithinDays(days == null ? 7 : days)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("uid", r.getUid());
            m.put("roleCode", r.getRoleCode());
            m.put("expireAt", r.getExpireAt());
            m.put("grantedBy", r.getGrantedBy());
            out.add(m);
        }
        return ResultJson.ok(out);
    }

    public ResultJson dataScope(String code) {
        Role r = roleService.get(code);
        if (r == null) return ResultJson.error("角色不存在");
        return ResultJson.ok(roleService.dataScopeOf(code));
    }

    public ResultJson saveDataScope(String code, RoleDataScopeRequest body) {
        roleService.saveDataScope(code, str(body == null ? null : body.getScopeType()),
                str(body == null ? null : body.getDepartmentId()));
        return ResultJson.ok("数据范围已保存");
    }

    public ResultJson overview() {
        return ResultJson.ok(roleService.overview());
    }

    public ResultJson menuRoles() {
        return ResultJson.ok(roleService.rolesByMenu());
    }

    public ResultJson memberCounts() {
        return ResultJson.ok(roleService.memberCountsByRole());
    }

    public ResultJson members(String code) {
        Role r = roleService.get(code);
        if (r == null) return ResultJson.error("角色不存在");
        return ResultJson.ok(roleService.membersOfRole(code));
    }

    public ResultJson permissionRoles() {
        return ResultJson.ok(roleService.rolesByPermission());
    }

    public ResultJson effective(String uid) {
        List<String> roles = userRoleService.rolesOf(uid);
        Map<String, Object> eff = roleService.effectivePermissionsOfUser(roles);
        return ResultJson.ok(Map.of(
                "uid", uid,
                "roles", roles,
                "permissions", eff.get("permissions"),
                "globalDenies", eff.get("globalDenies")));
    }

    public ResultJson denies(String code) {
        Role r = roleService.get(code);
        if (r == null) return ResultJson.error("角色不存在");
        return ResultJson.ok(roleService.denyRulesOfRole(code));
    }

    public ResultJson saveDenies(String code, RoleDeniesRequest body) {
        roleService.saveDenyRules(code, idMapList(body == null ? null : body.getDenies()));
        return ResultJson.ok("deny 规则已保存");
    }

    private static String str(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Integer intOrNull(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> idList(Object v) {
        return v instanceof List ? (List<String>) v : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> idMapList(Object v) {
        return v instanceof List ? (List<Map<String, Object>>) v : null;
    }
}
