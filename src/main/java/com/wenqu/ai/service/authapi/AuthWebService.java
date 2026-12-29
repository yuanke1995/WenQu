package com.wenqu.ai.service.authapi;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import com.wenqu.ai.dto.AuthChangePasswordRequest;
import com.wenqu.ai.dto.AuthInitializeRequest;
import com.wenqu.ai.dto.AuthLoginRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.auth.AdminInitLock;
import com.wenqu.ai.service.auth.AuthService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.tenant.TenantService;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.auth.BrandVo;
import com.wenqu.ai.vo.auth.FirstRunVo;
import com.wenqu.ai.vo.auth.LoginVo;
import lombok.RequiredArgsConstructor;


/** 登录鉴权接口编排：品牌、首次运行、初始化、登录、退出、本人改密。 */
@Service
@RequiredArgsConstructor
public class AuthWebService {

    private final AuthService authService;
    private final TenantService tenantService;
    private final RateLimitService rateLimitService;
    private final AdminInitLock adminInitLock;

    public ResultJson<BrandVo> brand(String tenant) {
        return ResultJson.ok(tenantService.brandOf(tenant));
    }

    public ResultJson<FirstRunVo> firstRun() {
        return ResultJson.ok(new FirstRunVo(authService.needsInitialize()));
    }

    public ResultJson<LoginVo> initialize(AuthInitializeRequest body, HttpServletRequest request) {
        rateLimitService.checkRateLimitAlways("login", "ip:" + ClientIp.of(request));
        String token = adminInitLock.acquire();
        try {
            return ResultJson.ok(authService.initializeAdmin(
                    body == null ? null : body.getUid(),
                    body == null ? null : body.getUsername(),
                    body == null ? null : body.getPassword()), "初始化成功");
        } finally {
            adminInitLock.release(token);
        }
    }

    public ResultJson<LoginVo> login(AuthLoginRequest body, HttpServletRequest request) {
        rateLimitService.checkRateLimitAlways("login", "ip:" + ClientIp.of(request));
        String id = body == null ? null : body.getIdentifier();
        if (id == null || id.isBlank()){ id = body == null ? null : body.getUid(); }
        return ResultJson.ok(authService.login(id, body == null ? null : body.getPassword()), "登录成功");
    }

    public ResultJson<String> logout(String authorization) {
        authService.logoutSession(authorization);
        return ResultJson.ok("已退出");
    }

    public ResultJson<String> changePassword(AuthChangePasswordRequest body) {
        authService.changePassword(RequestUser.uid(),
                body == null ? null : body.getOldPassword(),
                body == null ? null : body.getNewPassword());
        return ResultJson.ok("密码已修改");
    }
}
