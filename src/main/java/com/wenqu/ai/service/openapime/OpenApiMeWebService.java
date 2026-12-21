package com.wenqu.ai.service.openapime;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.UsageLogMapper;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.openapi.OpenApiRegistry;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.config.ConfigService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** API Key 自检视图：能力范围、发问身份、限流与近 30 天用量。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenApiMeWebService {

    private static final int USAGE_WINDOW_DAYS = 30;

    private final ApiKeyMapper apiKeyMapper;
    private final UsageLogMapper usageLogMapper;
    private final ConfigService configService;

    public Map<String, Object> me(HttpServletRequest request) {
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        if (keyId == null || keyId.isBlank()) {
            throw new BizException(401, "此端点只接受 API Key 凭据（X-Api-Key 或 Authorization: Bearer sk-…）；"
                    + "请在「个人设置 → API 密钥」签发后重试");
        }
        ApiKey key = apiKeyMapper.selectById(keyId);
        if (key == null) {
            throw new BizException(401, "API Key 记录已不存在，请在「个人设置 → API 密钥」重新签发");
        }
        List<String> scopes = ApiKeyService.parseScopes(key.getScopes());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", key.getName());
        out.put("keyPrefix", key.getKeyPrefix());
        out.put("scopes", scopes);
        out.put("actAs", key.getActAsUid() == null ? key.getCreatedBy() : key.getActAsUid());
        out.put("actAsBinding", "issuer");
        out.put("actAsNote", "Key 恒以签发人本人身份发问，不支持指定其他代表账号");
        out.put("expiresAt", key.getExpireAt() == null ? null : key.getExpireAt().toString());
        out.put("limits", limits());
        out.put("usage30d", usage30d(keyId));
        out.put("contract", OpenApiRegistry.PREFIX + "openapi.json");
        return out;
    }

    private Map<String, Object> limits() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", configService.getBoolean("ratelimit.enabled", false));
        m.put("windowSeconds", configService.getInt("ratelimit.windowSeconds", 60));
        m.put("chatPerMinute", configService.getInt("ratelimit.chatPerMinute", 10));
        m.put("embeddingPerMinute", configService.getInt("ratelimit.embeddingPerMinute", 60));
        m.put("note", "限流按「桶 + 租户 + 账号/IP」分桶，不是单把 Key 独占额度；0 表示该桶不限流");
        return m;
    }

    private Map<String, Object> usage30d(String keyId) {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            Map<String, Object> row = usageLogMapper.statOneApiKeyUsage(
                    keyId, LocalDateTime.now().minusDays(USAGE_WINDOW_DAYS));
            m.put("available", true);
            m.put("calls", row == null ? 0L : number(row.get("c")));
            m.put("tokens", row == null ? 0L : number(row.get("t")));
        } catch (Exception e) {
            log.warn("[API-KEY] /v1/me 用量聚合失败 key={}: {}", keyId, e.getMessage());
            m.put("available", false);
            m.put("reason", "用量台账暂不可查，本次自检不代表 0 次调用");
        }
        return m;
    }

    private static long number(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
