package com.wenqu.ai.service.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.model.ApiEndpoint;
import com.wenqu.ai.model.Menu;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.vo.rbac.RoleOverviewSummaryVo;
import com.wenqu.ai.vo.rbac.RoleOverviewVo;
import com.wenqu.ai.vo.rbac.RoleStatsVo;
import com.wenqu.ai.vo.rbac.RoleVo;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 权限域概览聚合（从 {@link RoleService#overview()} 抽出）。
 */
final class RoleOverviewSupport {

    private RoleOverviewSupport() {
    }

    /**
     * 权限域概览（权限页首屏与角色统计）：一次聚合角色、菜单、接口、授权点与临期授权。
     * <p>只读展示口径，不写任何表、不影响鉴权缓存。</p>
     */
    static RoleOverviewVo overview(RoleService service) {
        List<RoleVo> roles = RoleQuerySupport.list(service);
        Map<String, Long> memberCounts = RoleQuerySupport.memberCountsByRole(service);
        List<Menu> menus = service.menuMapper().selectList(null);
        List<ApiEndpoint> apis = service.apiEndpointMapper().selectList(null);
        Set<String> boundApiIds = new HashSet<>(service.menuApiMapper().boundApiIds());
        long permissionTotal = service.permissionCatalogMapper().allCodes().size();

        long activeRoles = roles.stream().filter(r -> r.status() == null || r.status() != 0).count();
        long adminRoles = roles.stream().filter(r -> r.adminFlag() != null && r.adminFlag() == 1).count();
        long emptyRoles = roles.stream()
                .filter(r -> (r.builtin() == null || r.builtin() != 1)
                        && memberCounts.getOrDefault(r.code(), 0L) == 0)
                .count();
        long hiddenMenus = menus.stream().filter(m -> m.getVisible() != null && m.getVisible() == 0).count();
        Set<String> visibleMenuIds = menus.stream()
                .filter(m -> m.getVisible() == null || m.getVisible() != 0)
                .map(Menu::getId).collect(Collectors.toSet());
        long apisWithoutPermission = apis.stream()
                .filter(a -> a.getPermissionCode() == null || a.getPermissionCode().isBlank()).count();
        long apisWithoutMenu = apis.stream().filter(a -> !boundApiIds.contains(a.getId())).count();
        long expiring = countExpiring(service);

        RoleOverviewSummaryVo summary = new RoleOverviewSummaryVo(
                roles.size(), activeRoles, adminRoles, emptyRoles, menus.size(), hiddenMenus,
                apis.size(), apisWithoutPermission, apisWithoutMenu, permissionTotal, expiring);

        List<RoleStatsVo> roleStats = new ArrayList<>();
        for (RoleVo role : roles) {
            roleStats.add(roleStats(service, role, memberCounts, visibleMenuIds));
        }
        return new RoleOverviewVo(summary, roleStats);
    }

    private static long countExpiring(RoleService service) {
        try {
            LocalDateTime now = LocalDateTime.now();
            return service.userRoleMapper().selectCount(new LambdaQueryWrapper<UserRole>()
                    .gt(UserRole::getExpireAt, now)
                    .le(UserRole::getExpireAt, now.plusDays(7)));
        } catch (Exception e) {
            return 0;
        }
    }

    private static RoleStatsVo roleStats(RoleService service, RoleVo role,
                                         Map<String, Long> memberCounts, Set<String> visibleMenuIds) {
        List<Map<String, Object>> rows = service.rolePermissionMapper().rowsOfRole(role.code());
        long allowCount = rows.stream().filter(r -> !"deny"
            .equalsIgnoreCase(String.valueOf(r.get("effect")))).count();
        long denyCount = rows.stream().filter(r -> "deny"
            .equalsIgnoreCase(String.valueOf(r.get("effect")))).count();
        return new RoleStatsVo(
                role.code(),
                memberCounts.getOrDefault(role.code(), 0L),
                service.roleMenuMapper().menuIdsOfRole(role.code()).stream()
                        .filter(visibleMenuIds::contains).count(),
                allowCount,
                denyCount,
                role.updateTime());
    }
}
