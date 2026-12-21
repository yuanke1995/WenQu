package com.wenqu.ai.service.shareapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.tenant.TenantService;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.util.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/** 分享链路租户归属绑定（按发布者租户执行，归属缺失 fail-closed）与客户端 IP 收口。 */
@Component
@RequiredArgsConstructor
public class ShareTenantGuard {
    private final TenantService tenantService;

    public <T> T inOwnerTenant(String uid, Supplier<T> body) {
        String tenant = uid == null || uid.isBlank() ? null : tenantService.tenantOf(uid);
        if (tenant == null || tenant.isBlank()) {
            throw new BizException(404, "分享链接无效或已停止访问");
        }
        return TenantContext.as(tenant, body);
    }

    public String clientIp(HttpServletRequest request) {
        return ClientIp.of(request);
    }

    public String clientIp(HttpServletRequest request, String fallback) {
        return ClientIp.of(request);
    }
}
