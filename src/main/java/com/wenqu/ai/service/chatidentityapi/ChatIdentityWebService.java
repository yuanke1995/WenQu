package com.wenqu.ai.service.chatidentityapi;

import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.config.DeploymentGuard;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.auth.AuthService;
import com.wenqu.ai.service.org.MenuService;
import com.wenqu.ai.service.tenant.TenantService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.identity.MeVo;
import com.wenqu.ai.vo.identity.MenuNodeVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 当前身份、权限、租户与可见菜单树聚合。 */
@Service
@RequiredArgsConstructor
public class ChatIdentityWebService {

    private final DeploymentGuard deploymentGuard;
    private final TenantService tenantService;
    private final AdminGuard adminGuard;
    private final AuthService authService;
    private final MenuService menuService;

    public ResultJson<MeVo> authMe(HttpServletRequest httpRequest) {
        AuthService.MeIdentity id = authService.identityOf(RequestUser.uid(), adminGuard.isAdmin(httpRequest));
        String tenant = TenantContext.current();
        if (tenant == null || tenant.isBlank()){ tenant = TenantContext.DEFAULT_TENANT; }
        List<MenuNodeVo> menus = menuService.menusForUser(RequestUser.uid());
        String tenantName = tenantService.nameOf(tenant);
        String profile = deploymentGuard.profile();
        boolean superadmin = RequestUser.superadmin();
        if (id.uid() == null) {
            return ResultJson.ok(new MeVo.Minimal(
                    id.user(), id.admin(), menus, tenant, tenantName, profile, superadmin));
        }
        return ResultJson.ok(new MeVo.Present(
                id.user(), id.uid(), id.username(), id.avatar(), id.email(), id.role(), id.roles(),
                id.departmentId(), id.admin(), menus, tenant, tenantName, profile, superadmin));
    }
}
