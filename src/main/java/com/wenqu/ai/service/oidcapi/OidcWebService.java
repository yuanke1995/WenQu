package com.wenqu.ai.service.oidcapi;

import com.wenqu.ai.dto.OidcExchangeCodeRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.auth.OidcService;
import com.wenqu.ai.service.auth.SsoLoginCodeService;
import com.wenqu.ai.vo.auth.SsoExchangeVo;
import com.wenqu.ai.vo.auth.OidcLoginUrlVo;
import com.wenqu.ai.vo.auth.PublicProvidersVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.net.URI;

/** OIDC 授权/回调/code 兑换编排。 */
@Service
@RequiredArgsConstructor
public class OidcWebService {

    private final OidcService oidcService;
    private final SsoLoginCodeService loginCodeService;

    public ResultJson<PublicProvidersVo> config() {
        return ResultJson.ok(oidcService.publicConfig());
    }

    public ResultJson<OidcLoginUrlVo> loginUrl(String providerId, String redirectPath,
                                               HttpServletRequest request) {
        return ResultJson.ok(new OidcLoginUrlVo(
                oidcService.loginUrl(providerId, redirectPath, request)));
    }

    public ResponseEntity<Void> callback(String code, String state, String error,
                                         String errorDescription, HttpServletRequest request) {
        String target;
        if (error != null && !error.isBlank()) {
            String detail = errorDescription == null || errorDescription.isBlank() ? error : errorDescription;
            target = oidcService.loginErrorRedirect("IdP 拒绝了本次登录：" + detail);
        } else {
            target = oidcService.handleCallback(code, state, request);
        }
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
    }

    public ResultJson<SsoExchangeVo> exchangeCode(OidcExchangeCodeRequest body) {
        return ResultJson.ok(loginCodeService.exchange(body == null ? null : body.getCode()), "登录成功");
    }
}
