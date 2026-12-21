package com.wenqu.ai.service.auth;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * SAML 回调 URL 编码工具（从 {@link SamlService} 抽出）。
 */
final class SamlUrlSupport {

    private SamlUrlSupport() {
    }

    static String urlEnc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
