package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.vo.auth.PublicProvidersVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.samlapi.SamlWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * SAML 2.0 单点登录端点：公开配置 / 登录入口。
 * <p>本类只做 HTTP 路由；认证源判定与重定向组装在 service.samlapi.SamlWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/auth/saml")
@RequiredArgsConstructor
@Tag(name = "单点登录（SAML）", description = "SAML 2.0 登录入口与公开配置；回调由 Spring Security SAML2 过滤链处理")
public class SamlController {

    private final SamlWebService webService;

    @Operation(summary = "SAML 可用认证源清单", description = "回 {providers:[{id,name}…]}：仅 enabled"
            + " 且配置完整的认证源；清单为空时前端不显示 SAML 登录入口")
    @GetMapping("/config")
    public ResultJson<PublicProvidersVo> config() {
        return webService.config();
    }

    @Operation(summary = "发起 SAML 登录", description = "302 到 IdP 的 SSO 地址；redirectPath 在登录成功后由前端接续跳转")
    @GetMapping("/login/{providerId}")
    public ResponseEntity<Void> login(@PathVariable String providerId,
                                      @RequestParam(value = "redirectPath", required = false) String redirectPath,
                                      HttpServletRequest request) {
        return webService.login(providerId, redirectPath, request);
    }
}
