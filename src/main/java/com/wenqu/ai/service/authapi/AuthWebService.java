package com.wenqu.ai.service.authapi;

import com.wenqu.ai.dto.AuthChangePasswordRequest;
import com.wenqu.ai.dto.AuthInitializeRequest;
import com.wenqu.ai.dto.AuthLoginRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.AuthService;
import com.wenqu.ai.service.TenantService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/** 登录鉴权接口编排：品牌、首次运行、初始化、登录、退出、本人改密。 */
@Service
@RequiredArgsConstructor
public class AuthWebService {

    private final AuthService authService;
    private final TenantService tenantService;

    public ResultJson brand(String tenant) {
        return ResultJson.ok(tenantService.brandOf(tenant));
    }

    public ResultJson firstRun() {
        return ResultJson.ok(Map.of("needsInitialize", authService.needsInitialize()));
    }

    public ResultJson initialize(AuthInitializeRequest body) {
        return ResultJson.ok(authService.initializeAdmin(
                body == null ? null : body.getUid(),
                body == null ? null : body.getUsername(),
                body == null ? null : body.getPassword()), "初始化成功");
    }

    public ResultJson login(AuthLoginRequest body) {
        String id = body == null ? null : body.getIdentifier();
        if (id == null || id.isBlank()) id = body == null ? null : body.getUid();
        return ResultJson.ok(authService.login(id, body == null ? null : body.getPassword()), "登录成功");
    }

    public ResultJson logout(String authorization) {
        authService.logoutSession(authorization);
        return ResultJson.ok("已退出");
    }

    public ResultJson changePassword(AuthChangePasswordRequest body) {
        authService.changePassword(RequestUser.uid(),
                body == null ? null : body.getOldPassword(),
                body == null ? null : body.getNewPassword());
        return ResultJson.ok("密码已修改");
    }
}
