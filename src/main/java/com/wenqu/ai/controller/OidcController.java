package com.wenqu.ai.controller;

import com.wenqu.ai.vo.auth.OidcLoginUrlVo;
import com.wenqu.ai.vo.auth.PublicProvidersVo;
import com.wenqu.ai.vo.auth.SsoExchangeVo;
import com.wenqu.ai.dto.OidcExchangeCodeRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.oidcapi.OidcWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 单点登录（OIDC）端点：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.oidcapi.OidcWebService。 */
@RestController
@RequestMapping("/api/ai/auth/oidc")
@RequiredArgsConstructor
@Tag(name = "单点登录（OIDC）", description = "OIDC 授权码流程：登录地址 / 回调 / code 兑换")
public class OidcController {

    private final OidcWebService webService;

    @Operation(summary = "OIDC 可用认证源清单", description = "回 {providers:[{id,name}…]}：仅 enabled"
            + " 且配置完整的认证源；清单为空时前端不显示单点登录入口")
    @GetMapping("/config")
    public ResultJson<PublicProvidersVo> config() {
        return webService.config();
    }

    @Operation(summary = "获取授权地址", description = "返回 {loginUrl}（已带一次性 state，state 内携带"
            + " providerId）；providerId 为认证源 ID，redirectPath 为登录成功后前端要去的路径")
    @GetMapping("/login-url")
    public ResultJson<OidcLoginUrlVo> loginUrl(@RequestParam(value = "providerId", required = false) String providerId,
                               @RequestParam(value = "redirectPath", required = false) String redirectPath,
                               HttpServletRequest request) {
        return webService.loginUrl(providerId, redirectPath, request);
    }

    @Operation(summary = "OIDC 回调", description = "由 IdP 重定向到此；302 跳回前端（成功带一次性 code，失败带 oidc_error）")
    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@RequestParam(value = "code", required = false) String code,
                                         @RequestParam(value = "state", required = false) String state,
                                         @RequestParam(value = "error", required = false) String error,
                                         @RequestParam(value = "error_description",
                                             required = false) String errorDescription,
                                         HttpServletRequest request) {
        return webService.callback(code, state, error, errorDescription, request);
    }

    @Operation(summary = "用一次性 code 兑换登录结果", description = "{\"code\":\"...\"}；返回 {token,"
            + " user, redirectPath}，code 一次性且 60 秒过期。OIDC 与 SAML 共用（SSO 登录结果兑换，与协议无关）")
    @PostMapping("/exchange-code")
    public ResultJson<SsoExchangeVo> exchangeCode(@RequestBody OidcExchangeCodeRequest body) {
        return webService.exchangeCode(body);
    }
}
