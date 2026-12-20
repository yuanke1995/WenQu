package com.wenqu.ai.util;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * 随机令牌生成（URL 安全 Base64、无 padding）。
 *
 * <p>租户邀请、开通邀请等一次性凭据共用；调用方只存哈希，明文只在创建时返回一次。
 *
 * @author yuanke
 */
public final class SecureTokens {

    private static final SecureRandom RANDOM = new SecureRandom();

    private SecureTokens() {
    }

    /** 生成 {@code byteLength} 字节熵的 URL 安全无填充令牌。 */
    public static String urlSafe(int byteLength) {
        byte[] bytes = new byte[byteLength];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
