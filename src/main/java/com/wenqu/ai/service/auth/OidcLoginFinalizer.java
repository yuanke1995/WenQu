package com.wenqu.ai.service.auth;

import java.time.LocalDateTime;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.OidcProvider;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.util.AuthCrypto;
import com.wenqu.ai.vo.auth.SsoExchangeVo;
import lombok.RequiredArgsConstructor;

/**
 * OIDC 回调末段：本地账号解析/建档、记最近登录时间、签发一次性登录 code 并拼出前端跳转地址。
 */
@Component
@RequiredArgsConstructor
public final class OidcLoginFinalizer {

    /** 前端回调路由（与 web/src/router.js 一致） */
    private static final String FRONTEND_CALLBACK_PATH = "/auth/oidc/callback";
    /** 前端登录页路径 */
    private static final String FRONTEND_LOGIN_PATH = "/login";

    private final UserMapper userMapper;
    private final AuthService authService;
    private final UserRoleService userRoleService;
    private final SsoLoginCodeService loginCodeService;
    private final ExternalUserService externalUserService;
    private final AuditService audit;

    String complete(OidcProvider p, OidcService.Extracted ex, String providerId, String redirectPath) {
        User user;
        try {
            user = resolveUser(p, ex);
        } catch (BizException e) {
            return frontBaseFallback() + FRONTEND_LOGIN_PATH + "?oidc_error=" + OidcProtocolSupport.enc(e.getMessage());
        }

        // 最近登录时间：OIDC 回调登录成功也记（与本地登录同口径，成员管理「最近登录时间」列同源）
        user.setLastLoginTime(LocalDateTime.now());
        userMapper.updateById(user);

        String oneTime = loginCodeService.issue(new SsoExchangeVo(
                issue(user), authService.userInfo(user), redirectPath));
        audit.record("[AUDIT] OIDC 登录成功 provider={} uid={} sub={} roles={}",
                providerId, user.getUid(), ex.sub(), userRoleService.rolesOf(user.getUid()));
        return frontBase(p) + FRONTEND_CALLBACK_PATH + "?code=" + OidcProtocolSupport.enc(oneTime);
    }

    /**
     * 把 OIDC 身份落到本地账号：三段式（已绑定 → 绑定既有账号 → 自动建档），
     * 语义统一在 {@link ExternalUserService}（OIDC/SAML 共用）。
     */
    private User resolveUser(OidcProvider p, OidcService.Extracted ex) {
        return externalUserService.resolveUser("OIDC", "oidc", p.getId(),
                new ExternalUserService.ExternalProfile(ex.sub(), ex.username(), ex.name(), ex.departmentName()),
                new ExternalUserService.ProvisionSpec(
                        p.getUseRawUsername() != null && p.getUseRawUsername() == 1,
                        p.getAutoCreateUser() != null && p.getAutoCreateUser() == 1,
                        p.getFetchDepartmentInfo() != null && p.getFetchDepartmentInfo() == 1,
                        p.getDefaultRole(), p.getDefaultDepartment()));
    }

    private String issue(User u) {
        // 第 7 参 tokenEpoch：OIDC 签发的令牌也要带会话代数（ep 声明），改密 / 强制下线才能一并踢掉 OIDC 会话，
        // 与 AuthService / SamlService 的登录签发同口径；会话治理把 issueToken 升到 7 参后漏改这里会编译失败。
        return AuthCrypto.issueToken(new AuthCrypto.TokenIssue(authService.secret(), authService.issuer(),
                authService.audience(), u.getUid(), userRoleService.primaryRole(u.getUid()),
                authService.ttlSeconds(), authService.tokenEpoch(u)));
    }

    private String frontBase(OidcProvider p) {
        String base = trimToNull(p.getFrontendBaseUrl());
        return base == null ? "" : base.replaceAll("/+$", "");
    }

    /**
     * 失败跳转的 frontBase 回落：回调时若 provider 已不可用无法取 frontBase，回落到相对路径
     * （同源部署场景下仍能带回登录页）。正常登录跳转由各 provider 的 frontBase 决定。
     */
    private String frontBaseFallback() {
        return "";
    }

    private static String trimToNull(String v) {
        if (v == null){ return null; }
        String s = v.trim();
        return s.isEmpty() ? null : s;
    }
}
