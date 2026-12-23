package com.wenqu.ai.service.auth;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.vo.auth.SsoExchangeVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * SSO 一次性登录 code 存储：OIDC 回调与 SAML ACS 成功后，把「token + user + redirectPath」
 * 暂存于此，浏览器只携带 code（60 秒一次性）跳回前端回调页，前端 POST
 * {@code /api/ai/auth/oidc/exchange-code} 兑换（兑换即失效）——登录令牌不落 URL，
 * 不进浏览器历史/访问日志。OIDC 与 SAML 共用：兑换端点语义是「SSO 登录结果兑换」，与协议无关。
 * <p>
 * 存 Redis（PX 过期 + GETDEL 一次性消费）：多副本部署下回调与兑换落到不同实例也能完成。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SsoLoginCodeService {

    /** 一次性登录 code 有效期（浏览器跳回前端后立即兑换，无需长） */
    private static final Duration LOGIN_CODE_TTL = Duration.ofSeconds(60);
    private static final String KEY_PREFIX = "wenqu:sso:login-code:";

    private final RedisUtil redisUtil;
    private final SecureRandom random = new SecureRandom();

    /** 暂存一次登录结果，返回一次性 code */
    public String issue(SsoExchangeVo payload) {
        String code = newToken();
        try {
            redisUtil.setString(KEY_PREFIX + code, JSON.toJSONString(payload), LOGIN_CODE_TTL);
        } catch (Exception e) {
            log.error("[AUTH] 一次性登录 code 存储失败（Redis 不可用）: {}", e.toString());
            throw new BizException(503, "登录状态存储不可用，请稍后重试");
        }
        return code;
    }

    /** 用一次性 code 兑换登录结果（兑换即失效，避免令牌留在浏览器历史/日志里） */
    public SsoExchangeVo exchange(String code) {
        if (code == null || code.isBlank()) {
            throw new BizException("登录 code 无效或已过期，请重新登录");
        }
        String raw;
        try {
            raw = redisUtil.getAndDeleteString(KEY_PREFIX + code);
        } catch (Exception e) {
            log.error("[AUTH] 一次性登录 code 读取失败（Redis 不可用）: {}", e.toString());
            throw new BizException(503, "登录状态存储不可用，请稍后重试");
        }
        if (raw == null || raw.isBlank()) {
            throw new BizException("登录 code 无效或已过期，请重新登录");
        }
        try {
            return JSON.parseObject(raw, SsoExchangeVo.class);
        } catch (Exception e) {
            throw new BizException("登录 code 无效或已过期，请重新登录");
        }
    }

    private String newToken() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
