package com.wenqu.ai.controller;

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
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.RoleDataScopeRequest;
import com.wenqu.ai.dto.RoleDeniesRequest;
import com.wenqu.ai.dto.RolePermissionsRequest;
import com.wenqu.ai.dto.RoleSaveRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.roleapi.RoleWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 角色管理接口（权限管理页）：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.roleapi.RoleWebService。 */
@RestController
@RequestMapping("/api/ai/role")
@RequiredArgsConstructor
@Tag(name = "角色管理", description = "角色 CRUD、菜单/接口绑定（RBAC）")
public class RoleController {

    private final RoleWebService webService;

    @Operation(summary = "角色列表", description = "内置角色在前；含停用角色（权限管理页展示全量）")
    @Permission("role:read")
    @GetMapping("/list")
    public ResultJson<List<RoleVo>> list() {
        return webService.list();
    }

    @Operation(summary = "角色下拉选项", description = "仅启用角色（成员管理建档用）：code/name/adminFlag/builtin")
    @Permission("role:read")
    @GetMapping("/options")
    public ResultJson<List<RoleOptionVo>> options() {
        return webService.options();
    }

    @Operation(summary = "新建角色", description = "body: code(小写字母开头≤20字符)/name(必填)/description/adminFlag(1=管理员级)")
    @Permission("role:manage")
    @PostMapping
    public ResultJson<RoleVo> create(@RequestBody RoleSaveRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "编辑角色", description = "内置角色仅可改名称/描述（管理员级与状态锁定）；自定义可全改")
    @Permission("role:manage")
    @PutMapping("/{code}")
    public ResultJson<String> update(@PathVariable("code") String code, @RequestBody RoleSaveRequest body) {
        return webService.update(code, body);
    }

    @Operation(summary = "删除角色", description = "内置角色与在用角色不可删；级联清菜单/接口绑定")
    @Permission("role:manage")
    @DeleteMapping("/{code}")
    public ResultJson<String> delete(@Parameter(description = "角色编码") @PathVariable("code") String code) {
        return webService.delete(code);
    }

    @Operation(summary = "角色的权限绑定", description = "返回该角色绑定的菜单 id、授权点 allow 集与 deny"
            + " 行：{menuIds, permissions, denies}（权限配置页回显；管理员级角色 permissions 恒空——判定时展开，deny 行照常回显）")
    @Permission("role:read")
    @GetMapping("/{code}/permissions")
    public ResultJson<RolePermissionVo> permissions(@PathVariable("code") String code) {
        return webService.permissions(code);
    }

    @Operation(summary = "授权点目录", description = "全部授权点（module 分组展示用）；目录事实源在代码 @Permission 注解，扫描器启动时登记")
    @Permission("role:read")
    @GetMapping("/permission-catalog")
    public ResultJson<List<PermissionCatalogVo>> permissionCatalog() {
        return webService.permissionCatalog();
    }

    @Operation(summary = "保存角色的权限绑定", description = "body: {menuIds:[...], permissions:[...],"
            + " denies?:[{permissionCode, exempt}]}（授权点粒度，唯一写入路径）。全量替换；管理员级角色无需 allow 绑定（判定时展开），deny 对管理员级同样生效")
    @Permission("role:manage")
    @PutMapping("/{code}/permissions")
    public ResultJson<String> savePermissions(@PathVariable("code") String code,
        @RequestBody RolePermissionsRequest body) {
        return webService.savePermissions(code, body);
    }

    @Operation(summary = "即将到期的临时授权", description = "未来 days 天内到期的角色绑定行（含已过期未清扫的），批次 C1"
            + " 提醒清单；{uid, roleCode, expireAt, grantedBy}")
    @Permission("role:read")
    @GetMapping("/expiring")
    public ResultJson<List<ExpiringGrantVo>> expiring(
            @Parameter(description = "未来天数，默认 7")
            @RequestParam(value = "days", defaultValue = "7") Integer days) {
        return webService.expiring(days);
    }

    @Operation(summary = "角色数据范围", description = "该角色的部门数据范围（批次 C2）：{scopeType, departmentId}；无行=own（谁建归谁）")
    @Permission("role:read")
    @GetMapping("/{code}/data-scope")
    public ResultJson<RoleDataScopeVo> dataScope(@PathVariable("code") String code) {
        return webService.dataScope(code);
    }

    @Operation(summary = "保存角色数据范围", description = "body: {scopeType:"
            + " all|own|department|department_and_children, departmentId?}；范围授予 READ（看），管理权仍在创建者")
    @Permission("role:manage")
    @PutMapping("/{code}/data-scope")
    public ResultJson<String> saveDataScope(@PathVariable("code") String code, @RequestBody RoleDataScopeRequest body) {
        return webService.saveDataScope(code, body);
    }

    @Operation(summary = "权限域概览", description = "角色/菜单/接口/授权点规模与异常项 + 各角色成员数、菜单数、授权点数（权限页首屏，只读聚合）")
    @Permission("role:read")
    @GetMapping("/overview")
    public ResultJson<RoleOverviewVo> overview() {
        return webService.overview();
    }

    @Operation(summary = "菜单 → 可见角色", description = "menuId → 角色编码清单（菜单页「可见角色」列反查，只读，不参与鉴权）")
    @Permission("role:read")
    @GetMapping("/menu-roles")
    public ResultJson<Map<String, List<String>>> menuRoles() {
        return webService.menuRoles();
    }

    @Operation(summary = "各角色成员数", description = "role_code → 用户数（角色列表徽标用，批次 D-2）")
    @Permission("role:read")
    @GetMapping("/members-counts")
    public ResultJson<Map<String, Long>> memberCounts() {
        return webService.memberCounts();
    }

    @Operation(summary = "角色成员清单", description = "挂着该角色的用户（uid/昵称/授予来源"
            + " granted_by=manual|idp/状态），批次 D-2；IdP 授予项在成员页只读不可改（D-5 同口径）")
    @Permission("role:read")
    @GetMapping("/{code}/members")
    public ResultJson<List<RoleMemberVo>> members(@PathVariable("code") String code) {
        return webService.members(code);
    }

    @Operation(summary = "授权点 → 已授权角色", description = "permission_code → 绑定它的角色编码清单（接口页「已授权角色」列用，批次 D-1；启用与停用角色都算）")
    @Permission("role:read")
    @GetMapping("/permission-roles")
    public ResultJson<Map<String, List<String>>> permissionRoles() {
        return webService.permissionRoles();
    }

    @Operation(summary = "用户的有效授权点视图", description = "给定 uid 算出其实际可用的授权点集合（各角色 allow 并集 − 全局"
            + " deny）与全局 deny 清单；管理员级返回 admin:all-allow 标记 + 对其生效的 deny。权限排查与验收用（方案 D-3）")
    @Permission("role:read")
    @GetMapping("/effective/{uid}")
    public ResultJson<RoleEffectiveVo> effective(@PathVariable("uid") String uid) {
        return webService.effective(uid);
    }

    @Operation(summary = "角色的 deny 规则", description = "返回该角色的 deny 行：[{permissionCode,"
            + " exempt}]（批次 B2；exempt=1 只在该角色内生效）")
    @Permission("role:read")
    @GetMapping("/{code}/denies")
    public ResultJson<List<DenyRuleVo>> denies(@PathVariable("code") String code) {
        return webService.denies(code);
    }

    @Operation(summary = "保存角色的 deny 规则", description = "body: {denies:[{permissionCode,"
            + " exempt}]} 全量替换（只动 deny 行，allow 绑定不受影响）。deny 优先于 allow（D3）；exempt=1 只在该角色内生效")
    @Permission("role:manage")
    @PutMapping("/{code}/denies")
    public ResultJson<String> saveDenies(@PathVariable("code") String code, @RequestBody RoleDeniesRequest body) {
        return webService.saveDenies(code, body);
    }
}
