package com.wenqu.ai.quota;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.assertj.core.api.Assertions.assertThat;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.util.RequestUser;

/** 配额主体解析：API Key 独立于代表账号，SYSTEM 不并进用户桶。 */
class QuotaSubjectResolverTest {

    @AfterEach
    void cleanup() {
        RequestContextHolder.resetRequestAttributes();
        RequestUser.clear();
    }

    @Test
    void apiKeyTakesPrecedenceOverUser() {
        RequestUser.set("u1", null, "user");
        bindRequestWithApiKey("k1");
        QuotaSubject subject = QuotaSubjectResolver.currentRequest();
        assertThat(subject).isNotNull();
        assertThat(subject.type()).isEqualTo(QuotaSubject.API_KEY);
        assertThat(subject.id()).isEqualTo("k1");
        assertThat(QuotaSubjectResolver.rateIdentity()).isEqualTo("api_key:k1");
    }

    @Test
    void loggedInUserFallsBackToUserBucket() {
        RequestUser.set("u1", null, "user");
        bindRequestWithApiKey(null);
        assertThat(QuotaSubjectResolver.rateIdentity()).isEqualTo("user:u1");
    }

    @Test
    void systemThreadHasNoSubject() {
        RequestUser.set(RequestUser.SYSTEM, null, "user");
        bindRequestWithApiKey(null);
        assertThat(QuotaSubjectResolver.currentRequest()).isNull();
        assertThat(QuotaSubjectResolver.rateIdentity()).isNull();
    }

    @Test
    void explicitResolutionPrefersKeyAndFallsBackToUser() {
        assertThat(QuotaSubjectResolver.rateIdentity("k9", "u1")).isEqualTo("api_key:k9");
        assertThat(QuotaSubjectResolver.rateIdentity(null, "u1")).isEqualTo("user:u1");
        assertThat(QuotaSubjectResolver.rateIdentity("  ", "u1")).isEqualTo("user:u1");
        assertThat(QuotaSubjectResolver.rateIdentity(null, RequestUser.SYSTEM)).isNull();
        assertThat(QuotaSubjectResolver.rateIdentity(null, null)).isNull();
    }

    @Test
    void subjectIdentityShape() {
        assertThat(QuotaSubject.share("s1").identity()).isEqualTo("share:s1");
        assertThat(QuotaSubject.system("schedule").identity()).isEqualTo("system:schedule");
    }

    private static void bindRequestWithApiKey(String keyId) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/ai/v1/chat/completions");
        if (keyId != null) {
            req.setAttribute(SecurityConfig.ATTR_API_KEY_ID, keyId);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }
}
