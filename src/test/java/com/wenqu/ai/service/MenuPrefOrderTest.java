package com.wenqu.ai.service;

import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.config.DeploymentGuard;
import com.wenqu.ai.mapper.MenuApiMapper;
import com.wenqu.ai.mapper.MenuMapper;
import com.wenqu.ai.mapper.RoleMenuMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Menu;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.org.MenuService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.vo.identity.MenuNodeVo;

/**
 * 个人侧栏偏好里的 order 是「保存当时的菜单快照」：之后新增的菜单不在其中。
 * 新增项应按菜单表 sortOrder 插回相邻位置，而不是一律补到末尾掉到「系统设置」下面
 * （实测：保存过侧栏布局的账号，配额与限流 47 排到了 系统设置 80 之后）。
 */
class MenuPrefOrderTest {

    private final MenuMapper menuMapper = mock(MenuMapper.class);
    private final RoleMenuMapper roleMenuMapper = mock(RoleMenuMapper.class);
    private final MenuApiMapper menuApiMapper = mock(MenuApiMapper.class);
    private final RoleService roleService = mock(RoleService.class);
    private final UserMapper userMapper = mock(UserMapper.class);
    private final UserRoleService userRoleService = mock(UserRoleService.class);
    private final AuditService audit = mock(AuditService.class);

    private MenuService service() {
        return new MenuService(audit, menuMapper, roleMenuMapper, menuApiMapper, roleService,
                userMapper, userRoleService, new DeploymentGuard("single", "standard"));
    }

    private static Menu menu(String id, int sortOrder) {
        Menu m = new Menu();
        m.setId(id);
        m.setName(id);
        m.setPath("/" + id);
        m.setSortOrder(sortOrder);
        m.setVisible(1);
        m.setBuiltin(1);
        return m;
    }

    private static List<String> idsOf(List<MenuNodeVo> tree) {
        return tree.stream().map(MenuNodeVo::id).toList();
    }

    @Test
    @DisplayName("保存过侧栏布局后新增的菜单：按 sortOrder 插回相邻位置，不补到系统设置之后")
    void newMenuInsertedBySortOrderAmongSavedOrder() {
        when(menuMapper.selectList(any())).thenReturn(List.of(
                menu("menu-agents", 20),
                menu("menu-security", 46),
                menu("menu-quota", 47),
                menu("menu-evaluation", 50),
                menu("menu-settings", 80)));
        when(roleService.isAdminAny(any())).thenReturn(true);
        String pref = "{\"order\":[\"menu-agents\",\"menu-security\","
                + "\"menu-evaluation\",\"menu-settings\"],\"hidden\":[]}";

        List<MenuNodeVo> tree = service().visibleMenusFor(List.of("admin"), pref);

        assertThat(idsOf(tree)).containsExactly(
                "menu-agents", "menu-security", "menu-quota", "menu-evaluation", "menu-settings");
    }

    @Test
    @DisplayName("新增菜单比偏好里的项都排得靠前：插到最前")
    void newMenuBeforeAllWhenSmallestSortOrder() {
        when(menuMapper.selectList(any())).thenReturn(List.of(
                menu("menu-new", 10),
                menu("menu-agents", 20),
                menu("menu-settings", 80)));
        when(roleService.isAdminAny(any())).thenReturn(true);
        String pref = "{\"order\":[\"menu-agents\",\"menu-settings\"],\"hidden\":[]}";

        List<MenuNodeVo> tree = service().visibleMenusFor(List.of("admin"), pref);

        assertThat(idsOf(tree)).containsExactly("menu-new", "menu-agents", "menu-settings");
    }

    @Test
    @DisplayName("新增菜单比偏好里的项都排得靠后：排到最后")
    void newMenuAfterAllWhenLargestSortOrder() {
        when(menuMapper.selectList(any())).thenReturn(List.of(
                menu("menu-agents", 20),
                menu("menu-new", 90),
                menu("menu-settings", 80)));
        when(roleService.isAdminAny(any())).thenReturn(true);
        String pref = "{\"order\":[\"menu-agents\",\"menu-settings\"],\"hidden\":[]}";

        List<MenuNodeVo> tree = service().visibleMenusFor(List.of("admin"), pref);

        assertThat(idsOf(tree)).containsExactly("menu-agents", "menu-settings", "menu-new");
    }
}
