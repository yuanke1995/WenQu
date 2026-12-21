package com.wenqu.ai.service.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Role;
import com.wenqu.ai.model.RoleDataScope;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.vo.rbac.DenyRuleVo;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 角色 CRUD 与菜单/授权点绑定的写入（从 {@link RoleService} 抽出）。
 */
public final class RoleCommandSupport {

    /** 角色编码规则：小写字母开头，允许小写字母/数字/下划线/连字符，≤20 字符（对齐 c_ai_user.role VARCHAR(20)） */
    private static final Pattern CODE_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{0,19}");

    private RoleCommandSupport() {
    }

    static Role create(RoleService service, String code, String name, String description, Integer adminFlag) {
        String c = normalizeCode(code);
        String n = normalizeName(name);
        if (RoleSnapshotCache.roles(service).containsKey(c)){ throw new BizException("角色编码已存在"); }
        Role r = new Role();
        r.setCode(c);
        r.setName(n);
        r.setDescription(trimOrNull(description));
        r.setAdminFlag(Integer.valueOf(1).equals(adminFlag) ? 1 : 0);
        r.setBuiltin(0);
        r.setStatus(1);
        service.roleMapper().insert(r);
        service.invalidateCaches();
        service.audit().record("[AUDIT] 新建角色 code={} name={} admin={}", c, n, r.getAdminFlag());
        return r;
    }

    /** 编辑角色入参包。 */
    record RoleUpdate(String code, String name, String description, Integer adminFlag, Integer status) {
    }

    static RoleUpdate roleUpdate(String code, String name, String description, Integer adminFlag, Integer status) {
        return new RoleUpdate(code, name, description, adminFlag, status);
    }

    /**
     * 编辑角色。内置角色仅允许改名称/描述（admin_flag/status/builtin 由代码语义锁定，
     * 防止把内置管理员改停用导致全员锁死）；自定义角色可改全部可编辑字段。
     */
    static void update(RoleService service, RoleUpdate cmd) {
        String code = cmd.code();
        String name = cmd.name();
        String description = cmd.description();
        Integer adminFlag = cmd.adminFlag();
        Integer status = cmd.status();
        Role r = service.roleMapper().selectById(code);
        if (r == null){ throw new BizException("角色不存在"); }
        boolean builtin = r.getBuiltin() != null && r.getBuiltin() == 1;
        if (name != null){ r.setName(normalizeName(name)); }
        if (description != null){ r.setDescription(trimOrNull(description)); }
        if (!builtin) {
            applyCustomFields(r, adminFlag, status);
        } else if ((adminFlag != null && adminFlag != r.getAdminFlag())
                || (status != null && !status.equals(r.getStatus()))) {
            throw new BizException("内置角色的管理员级与状态不可修改");
        }
        service.roleMapper().updateById(r);
        service.invalidateCaches();
        service.audit().record("[AUDIT] 编辑角色 code={} name={} admin={} status={}", code, r.getName(),
                r.getAdminFlag(), r.getStatus());
    }

    private static void applyCustomFields(Role r, Integer adminFlag, Integer status) {
        if (adminFlag != null){ r.setAdminFlag(adminFlag == 1 ? 1 : 0); }
        if (status != null) {
            if (status != 0 && status != 1){ throw new BizException("非法状态"); }
            r.setStatus(status);
        }
    }

    /** 删除角色：内置不可删；仍有用户挂靠不可删；级联清绑定 */
    static void delete(RoleService service, String code) {
        Role r = service.roleMapper().selectById(code);
        if (r == null){ throw new BizException("角色不存在"); }
        if (r.getBuiltin() != null && r.getBuiltin() == 1){ throw new BizException("内置角色不可删除"); }
        // 占用计数走 c_ai_user_role（多角色模型）；直接依赖 Mapper 而非 UserRoleService，避免服务环依赖
        // 过期行不占位：到期即失效的临时授权不该把角色钉成「删不掉」
        Long used = service.userRoleMapper().selectCount(
              activeRoleRows().eq(UserRole::getRoleCode, code));
        if (used != null && used > 0) {
            throw new BizException("仍有 " + used + " 名用户使用该角色，请先调整其角色");
        }
        service.roleMapper().deleteById(code);
        service.roleMenuMapper().unbindAllOfRole(code);
        service.rolePermissionMapper().unbindAllOfRoleById(code); // 删除角色连 deny 行一并清
        service.roleDataScopeMapper().deleteById(code);           // 数据范围行一并清（C2）
        service.resourceVisibilityService().invalidateScopes();   // 范围快照别等到 TTL
        service.invalidateCaches();
        service.audit().record("[AUDIT] 删除角色 code={} name={}", code, r.getName());
    }

    /**
     * 权限页唯一写入路径：菜单 + 授权点 allow + deny，一次事务全量替换。
     * <p>判定数据源只有 {@code c_ai_role_permission} 一张表。
     *
     * @param denies null=本次不动 deny 行；空表=清空
     */
    static void savePermissionPoints(RoleService service, String code, List<String> menuIds,
                                     List<String> permissionCodes, List<Map<String, Object>> denies) {
        requireRole(service, code);
        Set<String> validMenus = menuIdSet(service);
        service.roleMenuMapper().unbindAllOfRole(code);
        if (menuIds != null) {
            for (String id : menuIds) {
                if (id != null && validMenus.contains(id)){ service.roleMenuMapper().bind(code, id); }
            }
        }
        Set<String> knownPerms = new HashSet<>(service.permissionCatalogMapper().allCodes());
        // 清 allow 不分管理员级：管理员级只是「不落 allow 行」，不是「不清旧行」——
        // 否则关掉 admin_flag 时历史绑定会原样复活
        service.rolePermissionMapper().unbindAllowsOfRole(code);
        Set<String> granted = new LinkedHashSet<>();
        if (permissionCodes != null) {
            for (String perm : permissionCodes) {
                if (perm == null || perm.isBlank() || !knownPerms.contains(perm)){ continue; }
                if (granted.add(perm)){ service.rolePermissionMapper().bindAllow(code, perm); }
            }
        }
        // deny 与 allow 同源提交；管理员级也要能写 deny——「只读管理员」= admin_flag + deny 写类授权点
        int denyWritten = writeDenies(service, code, granted, denies);
        service.invalidateCaches();
        service.audit().record("[AUDIT] 保存角色权限绑定（授权点）code={} permissions={} menus={}{}", code,
                List.copyOf(granted), menuIds == null ? List.of() : menuIds,
                denyWritten < 0 ? "" : " denies=" + denies);
    }

    /**
     * 保存角色的 deny 规则（B2 全量替换，只动 deny 行）：{permissionCode, exempt} 列表。
     * deny 落在授权点粒度；exempt=1 表示只在该角色内部生效、不压其它角色给的 allow（D3 豁免）。
     */
    static void saveDenyRules(RoleService service, String code, List<Map<String, Object>> denies) {
        requireRole(service, code);
        int n = writeDenies(service, code, RoleSnapshotCache.permBindingOf(service, code).allows(), denies);
        service.invalidateCaches();
        service.audit().record("[AUDIT] 保存角色 deny 规则 code={} denies={}", code,
                denies == null ? List.of() : denies);
    }

    /**
     * deny 行的实际写入（全量替换语义）；返回真实写入条数。denies 为 null 表示本次不动 deny。
     * <p>同一授权点不能同时出现在 allow 与 deny 里：表主键不含 effect，同键第二行会被
     * {@code INSERT IGNORE} 静默丢弃，结果是「保存成功但权限没收紧」——这里当场拒绝并点名。
     */
    private static int writeDenies(RoleService service, String code, Set<String> allows,
                                   List<Map<String, Object>> denies) {
        if (denies == null){ return -1; }
        Set<String> knownPerms = new HashSet<>(service.permissionCatalogMapper().allCodes());
        List<String> conflicts = findDenyConflicts(allows, denies);
        if (!conflicts.isEmpty()) {
            throw new BizException("同一授权点不能同时允许和禁止：" + String.join("、", conflicts));
        }
        service.rolePermissionMapper().unbindDeniesOfRole(code);
        return bindDenies(service, code, knownPerms, denies);
    }

    private static List<String> findDenyConflicts(Set<String> allows, List<Map<String, Object>> denies) {
        List<String> conflicts = new ArrayList<>();
        for (Map<String, Object> d : denies) {
            if (d == null){ continue; }
            String perm = permissionCodeOf(d);
            if (perm != null && !perm.isEmpty() && allows != null && allows.contains(perm)){ conflicts.add(perm); }
        }
        return conflicts;
    }

    private static int bindDenies(RoleService service, String code, Set<String> knownPerms,
                                  List<Map<String, Object>> denies) {
        int n = 0;
        for (Map<String, Object> d : denies) {
            if (d == null){ continue; }
            String perm = permissionCodeOf(d);
            if (perm == null || perm.isEmpty() || !knownPerms.contains(perm)){ continue; }
            boolean exempt = Integer.valueOf(1).equals(safeInt(d.get("exempt")));
            n += service.rolePermissionMapper().bindDeny(code, perm, exempt ? 1 : 0);
        }
        return n;
    }

    private static String permissionCodeOf(Map<String, Object> d) {
        return d.get("permissionCode") == null ? null : String.valueOf(d.get("permissionCode")).trim();
    }

    private static Integer safeInt(Object o) {
        if (o instanceof Number n){ return n.intValue(); }
        try {
            return o == null ? 0 : Integer.valueOf(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    /** 某角色的 deny 行（权限页回显） */
    static List<DenyRuleVo> denyRulesOfRole(RoleService service, String code) {
        List<DenyRuleVo> out = new ArrayList<>();
        for (Map<String, Object> row : service.rolePermissionMapper().denyRowsOfRole(code)) {
            Object pc = row.get("permissionCode");
            Object ex = row.get("exempt");
            out.add(new DenyRuleVo(pc == null ? null : String.valueOf(pc),
                    ex instanceof Number n ? n.intValue() : null));
        }
        return out;
    }

    /** 保存角色数据范围（C2：角色自带数据范围，资源侧无共享入口） */
    static void saveDataScope(RoleService service, String code, String scopeType, String departmentId) {
        requireRole(service, code);
        String st = scopeType == null ? "own" : scopeType.trim();
        if (!Set.of("all", "own", "department", "department_and_children").contains(st)) {
            throw new BizException("非法数据范围类型");
        }
        RoleDataScope ds = service.roleDataScopeMapper().selectById(code);
        boolean create = ds == null;
        if (create) {
            ds = new RoleDataScope();
            ds.setRoleCode(code);
        }
        ds.setScopeType(st);
        ds.setDepartmentId("department".equals(st) || "department_and_children".equals(st)
                ? (departmentId == null || departmentId.isBlank() ? null : departmentId.trim()) : null);
        if (create){ service.roleDataScopeMapper().insert(ds); }
        else { service.roleDataScopeMapper().updateById(ds); }
        service.resourceVisibilityService().invalidateScopes();
        service.audit().record("[AUDIT] 保存角色数据范围 code={} scopeType={} departmentId={}",
                code, st, ds.getDepartmentId());
    }

    private static void requireRole(RoleService service, String code) {
        if (code == null || code.isBlank() || service.roleMapper().selectById(code) == null) {
            throw new BizException("角色不存在");
        }
    }

    private static Set<String> menuIdSet(RoleService service) {
        Set<String> s = new HashSet<>();
        for (com.wenqu.ai.model.Menu m : service.menuMapper().selectList(null)){ s.add(m.getId()); }
        return s;
    }

    /**
     * 未过期的角色行条件：到期行既不给权限，也不算「这个角色还有人」。
     * <p>反查/守门口径必须与判定同侧——{@code delete(code)} 的占用数、成员徽标、最后一名管理员
     * 保护按原始行算的话，一条已过期的管理员授权会同时骗过这三处：界面说角色删不掉、
     * 徽标说还有人挂着、并且挡住下一次管理员调整说「不能删最后一个」。
     */
    public static LambdaQueryWrapper<UserRole> activeRoleRows() {
        return new LambdaQueryWrapper<UserRole>()
                .and(w -> w.isNull(UserRole::getExpireAt)
                        .or().gt(UserRole::getExpireAt, LocalDateTime.now()));
    }

    private static String normalizeCode(String code) {
        String c = code == null ? "" : code.trim().toLowerCase();
        if (c.isEmpty()){ throw new BizException("角色编码不能为空"); }
        if (!CODE_PATTERN.matcher(c).matches()) {
            throw new BizException("角色编码不合法（小写字母开头，仅小写字母/数字/_/-，≤20 字符）");
        }
        return c;
    }

    private static String normalizeName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()){ throw new BizException("角色名称不能为空"); }
        if (n.length() > 50){ throw new BizException("角色名称过长（最多 50 字）"); }
        return n;
    }

    private static String trimOrNull(String s) {
        if (s == null){ return null; }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
