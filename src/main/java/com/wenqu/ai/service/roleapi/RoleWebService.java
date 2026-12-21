package com.wenqu.ai.service.roleapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.RoleDataScopeRequest;
import com.wenqu.ai.dto.RoleDeniesRequest;
import com.wenqu.ai.dto.RolePermissionsRequest;
import com.wenqu.ai.dto.RoleSaveRequest;
import com.wenqu.ai.model.Role;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.vo.rbac.DenyRuleVo;
import com.wenqu.ai.vo.rbac.ExpiringGrantVo;
import com.wenqu.ai.vo.rbac.PermissionCatalogVo;
import com.wenqu.ai.vo.rbac.RoleDataScopeVo;
import com.wenqu.ai.vo.rbac.RoleEffectiveVo;
import com.wenqu.ai.vo.rbac.RoleMemberVo;
import com.wenqu.ai.vo.rbac.RoleOptionVo;
import com.wenqu.ai.vo.rbac.RoleOverviewVo;
import com.wenqu.ai.vo.rbac.RolePermissionVo;
import com.wenqu.ai.vo.rbac.RoleVo;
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

    public ResultJson<List<RoleVo>> list() {
        return ResultJson.ok(roleService.list());
    }

    public ResultJson<List<RoleOptionVo>> options() {
        return ResultJson.ok(roleService.options());
    }

    public ResultJson<RoleVo> create(RoleSaveRequest body) {
        Role created = roleService.create(str(body == null ? null : body.getCode()),
                str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                intOrNull(body == null ? null : body.getAdminFlag()));
        return ResultJson.ok(new RoleVo(created.getCode(), created.getName(), created.getDescription(),
                created.getAdminFlag(), created.getBuiltin(), created.getStatus(), created.getCreateTime(),
                created.getTenantId(), created.getUpdateTime()), "已创建");
    }

    public ResultJson<String> update(String code, RoleSaveRequest body) {
        roleService.update(code, str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                intOrNull(body == null ? null : body.getAdminFlag()),
                intOrNull(body == null ? null : body.getStatus()));
        return ResultJson.ok("已保存");
    }

    public ResultJson<String> delete(String code) {
        roleService.delete(code);
        return ResultJson.ok("已删除");
    }

    public ResultJson<RolePermissionVo> permissions(String code) {
        Role r = roleService.get(code);
        if (r == null){ return ResultJson.error("角色不存在"); }
        return ResultJson.ok(new RolePermissionVo(
                roleService.menuIdsOf(code),
                roleService.allowPermissionsOfRole(code),
                denyMaps(roleService.denyRulesOfRole(code))));
    }

    /** deny 规则视图 → 原始结构（与改造前 {permissionCode,exempt} 逐键一致）。 */
    private static List<Map<String, Object>> denyMaps(List<DenyRuleVo> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DenyRuleVo d : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("permissionCode", d.permissionCode());
            m.put("exempt", d.exempt());
            out.add(m);
        }
        return out;
    }

    public ResultJson<List<PermissionCatalogVo>> permissionCatalog() {
        return ResultJson.ok(roleService.permissionCatalog());
    }

    public ResultJson<String> savePermissions(String code, RolePermissionsRequest body) {
        roleService.savePermissionPoints(code,
                idList(body == null ? null : body.getMenuIds()),
                idList(body == null ? null : body.getPermissions()),
                idMapList(body == null ? null : body.getDenies()));
        return ResultJson.ok("权限已保存");
    }

    public ResultJson<List<ExpiringGrantVo>> expiring(Integer days) {
        List<ExpiringGrantVo> out = new ArrayList<>();
        for (UserRole r : userRoleService.expiringWithinDays(days == null ? 7 : days)) {
            out.add(new ExpiringGrantVo(r.getUid(), r.getRoleCode(), r.getExpireAt(), r.getGrantedBy()));
        }
        return ResultJson.ok(out);
    }

    public ResultJson<RoleDataScopeVo> dataScope(String code) {
        Role r = roleService.get(code);
        if (r == null){ return ResultJson.error("角色不存在"); }
        return ResultJson.ok(roleService.dataScopeOf(code));
    }

    public ResultJson<String> saveDataScope(String code, RoleDataScopeRequest body) {
        roleService.saveDataScope(code, str(body == null ? null : body.getScopeType()),
                str(body == null ? null : body.getDepartmentId()));
        return ResultJson.ok("数据范围已保存");
    }

    public ResultJson<RoleOverviewVo> overview() {
        return ResultJson.ok(roleService.overview());
    }

    public ResultJson<Map<String, List<String>>> menuRoles() {
        return ResultJson.ok(roleService.rolesByMenu());
    }

    public ResultJson<Map<String, Long>> memberCounts() {
        return ResultJson.ok(roleService.memberCountsByRole());
    }

    public ResultJson<List<RoleMemberVo>> members(String code) {
        Role r = roleService.get(code);
        if (r == null){ return ResultJson.error("角色不存在"); }
        return ResultJson.ok(roleService.membersOfRole(code));
    }

    public ResultJson<Map<String, List<String>>> permissionRoles() {
        return ResultJson.ok(roleService.rolesByPermission());
    }

    public ResultJson<RoleEffectiveVo> effective(String uid) {
        List<String> roles = userRoleService.rolesOf(uid);
        RoleService.EffectivePermissions eff = roleService.effectivePermissionsOfUser(roles);
        return ResultJson.ok(new RoleEffectiveVo(uid, roles, eff.permissions(), eff.globalDenies()));
    }

    public ResultJson<List<DenyRuleVo>> denies(String code) {
        Role r = roleService.get(code);
        if (r == null){ return ResultJson.error("角色不存在"); }
        return ResultJson.ok(roleService.denyRulesOfRole(code));
    }

    public ResultJson<String> saveDenies(String code, RoleDeniesRequest body) {
        roleService.saveDenyRules(code, idMapList(body == null ? null : body.getDenies()));
        return ResultJson.ok("deny 规则已保存");
    }

    private static String str(Object v) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Integer intOrNull(Object v) {
        if (v == null || String.valueOf(v).isBlank()){ return null; }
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
