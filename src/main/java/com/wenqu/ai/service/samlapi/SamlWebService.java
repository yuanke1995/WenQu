package com.wenqu.ai.service.samlapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.service.SamlService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/** SAML 登录入口与公开配置编排。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SamlWebService {

    private final SamlService samlService;

    public ResultJson config() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("providers", samlService.listPublic());
        return ResultJson.ok(m);
    }

    public ResponseEntity<Void> login(String providerId, String redirectPath, HttpServletRequest request) {
        IdentityProvider p;
        String error = null;
        try {
            p = samlService.loadUsable(providerId);
        } catch (BizException e) {
            p = null;
            error = e.getMessage();
        }
        if (p == null) {
            log.warn("[SAML] 登录入口被拒 provider={}: {}", providerId, error);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(samlService.loginErrorRedirect(error == null ? "该认证源不可用或已停用" : error)))
                    .build();
        }
        HttpSession session = request.getSession(true);
        session.setAttribute("saml.redirectPath." + providerId,
                redirectPath == null || redirectPath.isBlank() ? "/" : redirectPath);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/saml2/authenticate/" + providerId))
                .build();
    }
}
