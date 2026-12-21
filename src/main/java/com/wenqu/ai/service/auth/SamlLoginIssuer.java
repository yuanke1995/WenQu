package com.wenqu.ai.service.auth;

import java.time.LocalDateTime;
import org.springframework.stereotype.Component;
import com.fasterxml.jackson.databind.JsonNode;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.util.AuthCrypto;
import com.wenqu.ai.vo.auth.SsoExchangeVo;
import lombok.RequiredArgsConstructor;

/**
 * SAML 登录成功后的本地账号落位与 JWT / 一次性 code 签发（从 {@link SamlService} 抽出）。
 */
@Component
@RequiredArgsConstructor
final class SamlLoginIssuer {

    private final AuditService audit;
    private final UserMapper userMapper;
    private final AuthService authService;
    private final UserRoleService userRoleService;
    private final SsoLoginCodeService loginCodeService;
    private final ExternalUserService externalUserService;

    /** 一次 SAML 登录收口所需的外部输入。 */
    record LoginSpec(IdentityProvider provider, JsonNode config, ExternalUserService.ExternalProfile profile,
                     String nameId, String redirectPath, String redirectPrefix) {
    }

    /** 落位用户 → 更新最近登录 → 签发 JWT → 一次性 code → 回调 URL。 */
    String completeLogin(LoginSpec spec) {
        IdentityProvider p = spec.provider();
        JsonNode c = spec.config();
        ExternalUserService.ExternalProfile profile = spec.profile();
        String nameId = spec.nameId();
        String redirectPath = spec.redirectPath();
        String redirectPrefix = spec.redirectPrefix();
        User user = externalUserService.resolveUser("SAML", "saml", p.getId(), profile,
                new ExternalUserService.ProvisionSpec(
                        bool(c, "useRawUsername", false),
                        p.getAutoCreateUser() == null || p.getAutoCreateUser() == 1,
                        bool(c, "fetchDepartmentInfo", false),
                        p.getDefaultRole(), p.getDefaultDepartment()));
        user.setLastLoginTime(LocalDateTime.now());
        userMapper.updateById(user);

        String oneTime = loginCodeService.issue(new SsoExchangeVo(
                AuthCrypto.issueToken(new AuthCrypto.TokenIssue(authService.secret(), authService.issuer(),
                        authService.audience(), user.getUid(), userRoleService.primaryRole(user.getUid()),
                        authService.ttlSeconds(), authService.tokenEpoch(user))),
                authService.userInfo(user),
                redirectPath == null || redirectPath.isBlank() ? "/" : redirectPath));
        audit.record("[AUDIT] SAML 登录成功 provider={} uid={} nameId={} roles={}",
                p.getId(), user.getUid(), nameId, userRoleService.rolesOf(user.getUid()));
        return redirectPrefix + SamlUrlSupport.urlEnc(oneTime);
    }

    private static boolean bool(JsonNode node, String field, boolean dft) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? dft : v.asBoolean(dft);
    }
}
