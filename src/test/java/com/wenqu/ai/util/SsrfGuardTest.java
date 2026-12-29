package com.wenqu.ai.util;

import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.wenqu.ai.common.BizException;

class SsrfGuardTest {

    @Test
    @DisplayName("内网/本机/云 metadata 地址与特殊 IPv6 段全部拒绝")
    void blocksPrivateAndMetadataTargets() {
        String[] blocked = {
                "http://127.0.0.1/x",
                "http://localhost/x",
                "http://10.0.0.1/x",
                "http://172.16.0.1/x",
                "http://192.168.1.1/x",
                "http://169.254.169.254/latest/meta-data",
                "http://100.100.100.200/x",
                "http://100.64.0.1/x",
                "http://0.0.0.0/x",
                "http://255.255.255.255/x",
                "http://[::1]/x",
                "http://[fd00::1]/x",
                "http://[fe80::1]/x",
                "http://[::ffff:127.0.0.1]/x",
                "http://[64:ff9b::7f00:1]/x",
                "http://[2002:7f00:1::]/x"
        };
        for (String url : blocked) {
            assertThatThrownBy(() -> SsrfGuard.requirePublicHost(URI.create(url)))
                    .as("应拒绝 %s", url)
                    .isInstanceOf(BizException.class);
        }
    }

    @Test
    @DisplayName("公网地址放行，非 http(s) 与缺主机名拒绝")
    void allowsPublicAndRejectsOtherSchemes() {
        assertThatCode(() -> SsrfGuard.requirePublicHost(URI.create("http://8.8.8.8/x")))
                .doesNotThrowAnyException();
        assertThatCode(() -> SsrfGuard.requirePublicHost(URI.create("https://[2001:4860:4860::8888]/x")))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> SsrfGuard.requirePublicHost(URI.create("ftp://8.8.8.8/x")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> SsrfGuard.requirePublicHost(URI.create("http:///x")))
                .isInstanceOf(BizException.class);
    }
}
