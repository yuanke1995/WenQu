package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.vo.auth.BrandVo;
import com.wenqu.ai.vo.auth.FirstRunVo;
import com.wenqu.ai.vo.auth.LoginVo;
import com.wenqu.ai.dto.AuthChangePasswordRequest;
import com.wenqu.ai.dto.AuthInitializeRequest;
import com.wenqu.ai.dto.AuthLoginRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.authapi.AuthWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 登录鉴权：首次运行初始化、登录、退出、本人改密。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.authapi.AuthWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/auth")
@RequiredArgsConstructor
@Tag(name = "登录鉴权", description = "本地登录：初始化管理员 / 登录 / 退出 / 改密")
public class AuthController {

    private final AuthWebService webService;

    @Operation(summary = "登录页租户品牌",
            description = "免登录：?tenant= 或子域命中时返回该租户的品牌；不存在/停用/归档回落 default 且 available=false")
    @GetMapping("/brand")
    public ResultJson<BrandVo> brand(@RequestParam(value = "tenant", required = false) String tenant) {
        return webService.brand(tenant);
    }

    @Operation(summary = "是否首次运行", description = "{needsInitialize:true} 表示尚无任何已设密码的账号，前端应引导初始化管理员")
    @GetMapping("/first-run")
    public ResultJson<FirstRunVo> firstRun() {
        return webService.firstRun();
    }

    @Operation(summary = "初始化管理员", description = "仅在首次运行时可用：{\"uid\":\"admin\","
            + "\"username\":\"管理员\",\"password\":\"...\"}；成功后直接返回登录令牌")
    @PostMapping("/initialize")
    public ResultJson<LoginVo> initialize(@RequestBody AuthInitializeRequest body, HttpServletRequest request) {
        return webService.initialize(body, request);
    }

    @Operation(summary = "登录", description = "{\"identifier\":\"登录账号（uid）\","
            + "\"password\":\"...\"}；返回 {token, user}；昵称仅作展示、不参与登录")
    @PostMapping("/login")
    public ResultJson<LoginVo> login(@RequestBody AuthLoginRequest body, HttpServletRequest request) {
        return webService.login(body, request);
    }

    @Operation(summary = "退出登录", description = "令牌为无状态，前端清除本地令牌即可；服务端顺手回收当前设备的在线会话")
    @PostMapping("/logout")
    public ResultJson<String> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return webService.logout(authorization);
    }

    @Operation(summary = "修改本人密码", description = "{\"oldPassword\":\"...\",\"newPassword\":\"...\"}")
    @Permission("self:password")
    @PostMapping("/password")
    public ResultJson<String> changePassword(@RequestBody AuthChangePasswordRequest body) {
        return webService.changePassword(body);
    }
}
