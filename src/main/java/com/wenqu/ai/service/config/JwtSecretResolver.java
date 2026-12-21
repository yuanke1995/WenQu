package com.wenqu.ai.service.config;

import com.wenqu.ai.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * 登录令牌签名密钥解析：配置值优先，仅 local profile 允许临时随机密钥，其余 profile 缺失即失败。
 */
@Slf4j
final class JwtSecretResolver {

    private static final String DEV_PROFILE = "local";

    private final AppProperties properties;
    private final Environment environment;

    JwtSecretResolver(AppProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    String resolve() {
        String fromConfig = properties.getAuth().getJwtSecret();
        if (fromConfig != null && !fromConfig.isBlank()) {
            return fromConfig.trim();
        }
        if (environment.acceptsProfiles(Profiles.of(DEV_PROFILE))) {
            log.warn("[Secrets] 未配置 AI_JWT_SECRET，已按 local profile 生成临时随机密钥（重启后全员令牌失效，"
                    + "多副本无法互验）。非 local profile 缺该密钥会直接启动失败");
            return randomSecret();
        }
        throw new IllegalStateException("缺少登录令牌签名密钥 AI_JWT_SECRET（当前 profile 不是 " + DEV_PROFILE
                + "）：请注入 ≥32 位随机串且各副本一致。多副本用随机密钥会各签各验，登录会随机 401");
    }

    private static String randomSecret() {
        byte[] buf = new byte[48];
        new SecureRandom().nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }
}
