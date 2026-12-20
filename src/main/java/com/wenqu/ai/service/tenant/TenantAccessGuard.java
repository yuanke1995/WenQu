package com.wenqu.ai.service.tenant;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 租户域访问守卫：权限点判断、平台级/超级管理员门槛、本租户可读判据与客户端 IP 取用。
 * 错误文案与原 TenantController 完全一致（不同端点失败语义不同，拒绝由调用方决定返回还是抛出）。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class TenantAccessGuard {

    private final AdminGuard adminGuard;

    public boolean hasPermission(HttpServletRequest request, String permission) {
        return adminGuard.requirePermission(request, permission);
    }

    /** 批准/邀请类：仅平台级管理员（超管）可处理。 */
    public void requireSuper(HttpServletRequest request) {
        if (!hasPermission(request, "tenant:manage")) {
            throw new BizException("开通申请仅管理员可处理");
        }
        if (!RequestUser.superadmin()) {
            throw new BizException("批准租户开通申请仅平台级管理员可执行");
        }
    }

    /** 平台级租户动作（直开/启停/划人/归档/套餐/品牌）：必须是平台级管理员。 */
    public void requirePlatform(HttpServletRequest request) {
        if (!hasPermission(request, "tenant:manage")) {
            throw new BizException("租户管理仅管理员可操作");
        }
        if (!RequestUser.superadmin()) {
            throw new BizException("该动作是平台级租户管理，仅平台级管理员可执行");
        }
    }

    /** 平台级可读任意租户；租户管理员只能读自己这一家。 */
    public void requireTenantReadable(String id, HttpServletRequest request) {
        if (!hasPermission(request, "tenant:read")) {
            throw new BizException("租户管理仅管理员可查看");
        }
        String mine = TenantContext.current();
        if (!RequestUser.superadmin() && (mine == null || !mine.equals(id))) {
            throw new BizException("只能查看本租户");
        }
    }

    public String clientIp(HttpServletRequest request) {
        return ClientIp.of(request);
    }

    public boolean isSuperadmin() {
        return RequestUser.superadmin();
    }

    public String currentTenant() {
        return TenantContext.current();
    }
}
