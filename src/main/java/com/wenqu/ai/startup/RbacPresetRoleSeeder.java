package com.wenqu.ai.startup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ApiEndpointMapper;
import com.wenqu.ai.mapper.RoleMapper;
import com.wenqu.ai.mapper.RoleMenuMapper;
import com.wenqu.ai.mapper.RolePermissionMapper;
import com.wenqu.ai.model.ApiEndpoint;
import com.wenqu.ai.model.Role;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 受限管理员预设角色种子（只读管理员 / 运维管理员）与通用角色插入。
 * 从 {@link RbacSeedRunner} 拆出：授权点推导与预设角色创建是独立的一组职责。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RbacPresetRoleSeeder {

    private final RoleMapper roleMapper;
    private final RoleMenuMapper roleMenuMapper;
    private final RolePermissionMapper rolePermissionMapper;
    private final ApiEndpointMapper apiEndpointMapper;

    /**
     * 受限管理员预设：「只读管理员」「运维管理员」。
     * 授权点集合是数据不是代码——管理员可在权限页随时调整；种子只负责首次建角色。
     * 均为非管理员级（admin_flag=0）：判定按授权点走，不再依赖 admin_flag 直通。
     */
    public void seedRestrictedAdmins(Set<String> validMenuIds) {
        // 只读管理员：全部「只读型」授权点（名下端点全为 GET）+ 个人资产 self 点；
        // 看得见全部页面（全菜单绑定），改不动任何东西（没有 write/delete/publish/manage 允许行）
        List<String> readonlyPerms = readonlyPermissions();
        // 运维管理员：运维域整包（数据清单；运行期可在权限页增删）
        List<String> opsPerms = List.of("ops:read", "ops:manage", "trace:read", "trace:manage", "audit:read",
                "audit:verify", "stats:read", "search-index:manage", "desc-cache:manage", "config:read",
                "content-safety:manage", "manual:sync", "retrieval-debug:run",
                // 会话治理与公告定向要读成员/部门/角色；只读权限，不含任何成员写操作
                "user:read", "department:read", "role:read");
        seedPresetRole(new Preset("readonly-admin", "只读管理员",
                "内置：全部页面可见，全部动作只读（写类端点 403）", readonlyPerms, validMenuIds),
                validMenuIds);
        seedPresetRole(new Preset("ops-admin", "运维管理员",
                "内置：运维域（巡检/追踪/审计/统计/索引维护），不碰业务配置",
                opsPerms, Set.of("menu-settings", "menu-audit-events", "menu-stats",
                        "menu-evaluation", "menu-security")), validMenuIds);
    }

    /** 全部「只读型」授权点：名下端点全为 GET/ALL，或个人资产 self: 点 */
    private List<String> readonlyPermissions() {
        List<String> readonlyPerms = new ArrayList<>();
        Map<String, List<ApiEndpoint>> byPerm = new LinkedHashMap<>();
        for (ApiEndpoint api : apiEndpointMapper.selectList(null)) {
            if (api.getPermissionCode() == null || api.getPermissionCode().isBlank()){ continue; }
            byPerm.computeIfAbsent(api.getPermissionCode(), k -> new ArrayList<>()).add(api);
        }
        for (Map.Entry<String, List<ApiEndpoint>> e : byPerm.entrySet()) {
            if (isReadonlyPerm(e.getKey(), e.getValue())){ readonlyPerms.add(e.getKey()); }
        }
        return readonlyPerms;
    }

    private boolean isReadonlyPerm(String perm, List<ApiEndpoint> apis) {
        if (perm.startsWith("self:")){ return true; }
        for (ApiEndpoint api : apis) {
            if (!"GET".equalsIgnoreCase(api.getMethod()) && !"ALL".equalsIgnoreCase(api.getMethod())) {
                return false;
            }
        }
        return true;
    }

    /** 单个受限管理员预设的角色元数据、授权点与菜单绑定。 */
    private record Preset(String code, String name, String desc, List<String> perms,
                          Set<String> wantedMenus) {
    }

    /** 单个受限管理员预设：角色缺失才建（幂等），建完绑菜单（限定在现存菜单内）与授权点 */
    private void seedPresetRole(Preset preset, Set<String> validMenuIds) {
        String code = preset.code();
        // 同上：显式 (tenant_id, code) 查缺，防平台视图下的全局可见性误判
        Role presetExist = roleMapper.selectOne(new LambdaQueryWrapper<Role>()
                .eq(Role::getCode, code).apply("tenant_id = {0}", TenantContext.current()));
        if (presetExist != null){ return; }
        insertRole(code, preset.name(), preset.desc(), 0);
        int pm = 0, pp = 0;
        Set<String> wantedMenus = preset.wantedMenus();
        if (wantedMenus != null) {
            for (String mid : wantedMenus) {
                if (validMenuIds != null && !validMenuIds.contains(mid)){ continue; }// 预设菜单已退役则跳过// 预设菜单已退役则跳过
                pm += roleMenuMapper.bind(code, mid);
            }
        }
        if (preset.perms() != null) {
            for (String perm : preset.perms()) {
                pp += rolePermissionMapper.bindAllow(code, perm);
            }
        }
        log.info("[RbacSeed] 已预置受限管理员角色 {}（菜单 {} 条，授权点 {} 个）", code, pm, pp);
    }

    /** 插入内置角色（adminFlag 区分管理员级/普通） */
    void insertRole(String code, String name, String desc, int adminFlag) {
        Role r = new Role();
        r.setCode(code);
        r.setName(name);
        r.setDescription(desc);
        r.setAdminFlag(adminFlag);
        r.setBuiltin(1);
        r.setStatus(1);
        r.setCreateTime(LocalDateTime.now());
        roleMapper.insert(r);
    }
}
