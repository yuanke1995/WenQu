package com.wenqu.ai.service.chatidentityapi;

import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.config.DeploymentGuard;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.AuthService;
import com.wenqu.ai.service.MenuService;
import com.wenqu.ai.service.TenantService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/** 当前身份、权限、租户与可见菜单树聚合。 */
@Service
@RequiredArgsConstructor
public class ChatIdentityWebService {

    private final DeploymentGuard deploymentGuard;
    private final TenantService tenantService;
    private final AdminGuard adminGuard;
    private final AuthService authService;
    private final MenuService menuService;

    public ResultJson authMe(HttpServletRequest httpRequest) {
        Map<String, Object> me = authService.currentUser(RequestUser.uid(), adminGuard.isAdmin(httpRequest));
        me.put("menus", menuService.menusForUser(RequestUser.uid()));
        String tenant = TenantContext.current();
        if (tenant == null || tenant.isBlank()) tenant = TenantContext.DEFAULT_TENANT;
        me.put("tenant", tenant);
        me.put("tenantName", tenantService.nameOf(tenant));
        me.put("profile", deploymentGuard.profile());
        me.put("superadmin", RequestUser.superadmin());
        return ResultJson.ok(me);
    }
}
