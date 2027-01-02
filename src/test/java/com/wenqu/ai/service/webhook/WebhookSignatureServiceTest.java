package com.wenqu.ai.service.webhook;

import java.time.Instant;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

/** 签名 v1/v2、双签与时间戳窗口测试。 */
class WebhookSignatureServiceTest {

    private static final String SECRET = "whsec_test_1234567890";
    private static final String PREV = "whsec_prev_0987654321";
    private static final String BODY = "{\"event\":\"agent.turn.finished\",\"data\":{\"status\":\"completed\"}}";

    @Test
    void v2SignatureWithTimestamp() {
        long now = Instant.now().getEpochSecond();
        String header = WebhookSignatureService.sign(SECRET, BODY, null);
        assertTrue(header.startsWith("t="));
        assertTrue(header.contains(",v1="));
        assertTrue(WebhookSignatureService.verify(header, SECRET, BODY, now));
        assertFalse(WebhookSignatureService.verify(header, SECRET, BODY + " ", now));
        assertFalse(WebhookSignatureService.verify(header, SECRET, BODY,
                now + WebhookSignatureService.TIMESTAMP_TOLERANCE_SEC + 10));
    }

    @Test
    void rotationDualSigningAcceptsBothSecrets() {
        String header = WebhookSignatureService.sign(SECRET, BODY, PREV);
        assertTrue(header.split(",v1=").length == 3);
        long now = Instant.now().getEpochSecond();
        assertTrue(WebhookSignatureService.verify(header, SECRET, BODY, now));
        assertTrue(WebhookSignatureService.verify(header, PREV, BODY, now));
        assertFalse(WebhookSignatureService.verify(header, "whsec_other", BODY, now));
    }

    @Test
    void blankSecretDoesNotSign() {
        org.junit.jupiter.api.Assertions.assertNull(WebhookSignatureService.sign(null, BODY, null));
        org.junit.jupiter.api.Assertions.assertNull(WebhookSignatureService.sign("  ", BODY, null));
    }
}
