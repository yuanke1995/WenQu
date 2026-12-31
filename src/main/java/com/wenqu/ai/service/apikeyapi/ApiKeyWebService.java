package com.wenqu.ai.service.apikeyapi;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ApiKeyCreateRequest;
import com.wenqu.ai.dto.ApiKeyScopesRequest;
import com.wenqu.ai.dto.ApiKeyToggleRequest;
import com.wenqu.ai.dto.ApiKeyUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.UsageLogMapper;
import com.wenqu.ai.openapi.OpenApiRegistry;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.openapime.OpenApiMeWebService;
import com.wenqu.ai.service.openapi.OpenApiFunnelService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.apikey.ApiKeyCreatedVo;
import com.wenqu.ai.vo.apikey.ApiKeyIdVo;
import com.wenqu.ai.vo.apikey.ApiKeyInsightsVo;
import com.wenqu.ai.vo.apikey.ApiKeyQuotaVo;
import com.wenqu.ai.vo.apikey.ApiKeyRevealVo;
import com.wenqu.ai.vo.apikey.ApiKeyRotatedVo;
import com.wenqu.ai.vo.apikey.ApiKeyRowVo;
import com.wenqu.ai.vo.apikey.ApiKeyScopesSetVo;
import com.wenqu.ai.vo.apikey.ApiKeyScopesVo;
import com.wenqu.ai.vo.apikey.ApiKeyToggleVo;
import com.wenqu.ai.vo.apikey.ApiKeyUpdateVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** API Key 管理接口编排：用量小计聚合、请求解析与过期时间校验。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyWebService {

    private final UsageLogMapper usageLogMapper;
    private final ApiKeyService apiKeyService;
    private final OpenApiRegistry openApiRegistry;
    private final OpenApiFunnelService funnelService;
    private final ConfigService configService;
    private final OpenApiMeWebService openApiMeWebService;

    public ResultJson<List<ApiKeyRowVo>> list() {
        Map<String, Map<String, Object>> usage = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : usageLogMapper.statApiKeyUsage(
                    RequestUser.uid(), LocalDateTime.now().minusDays(30))) {
                Object k = r.get("k");
                if (k != null){ usage.put(String.valueOf(k), r); }
            }
        } catch (Exception e) {
            log.warn("[API-KEY] 用量小计聚合失败（列表照常返回）: {}", e.getMessage());
        }
        List<ApiKeyRowVo> out = new ArrayList<>();
        for (ApiKeyRowVo row : apiKeyService.list()) {
            Map<String, Object> u = row.id() == null ? null : usage.get(row.id());
            out.add(new ApiKeyRowVo(row.id(), row.name(), row.keyPrefix(), row.disabled(), row.scopes(),
                    row.mcpEnabled(), row.expired(), row.expireAt(), row.lastUsedAt(), row.actAsUid(),
                    row.createdBy(), row.createTime(),
                    u == null ? 0 : ((Number) u.getOrDefault("c", 0)).intValue(),
                    u == null ? 0L : ((Number) u.getOrDefault("t", 0L)).longValue()));
        }
        return ResultJson.ok(out);
    }

    public ResultJson<ApiKeyCreatedVo> create(ApiKeyCreateRequest body) {
        String name = str(body == null ? null : body.getName());
        LocalDateTime expireAt = parseExpire(str(body == null ? null : body.getExpireAt()));
        List<String> scopes = ApiKeyService.normalizeScopes(body == null ? null : body.getScopes());
        return ResultJson.ok(apiKeyService.create(name, expireAt, RequestUser.uid(), scopes));
    }

    public ResultJson<ApiKeyScopesSetVo> setScopes(String id, ApiKeyScopesRequest body) {
        List<String> scopes = ApiKeyService.normalizeScopes(body == null ? null : body.getScopes());
        apiKeyService.updateScopes(id, scopes);
        return ResultJson.ok(new ApiKeyScopesSetVo(id,
                scopes == null || scopes.isEmpty() ? ApiKeyService.DEFAULT_SCOPES : scopes));
    }

    public ResultJson<ApiKeyScopesVo> scopes() {
        return ResultJson.ok(new ApiKeyScopesVo(ApiKeyService.ALL_SCOPES, ApiKeyService.DEFAULT_SCOPES,
                openApiRegistry.scopeEndpoints()));
    }

    public ResultJson<ApiKeyRevealVo> reveal(String id) {
        return ResultJson.ok(new ApiKeyRevealVo(apiKeyService.reveal(id)));
    }

    public ResultJson<ApiKeyUpdateVo> update(String id, ApiKeyUpdateRequest body) {
        String name = body == null ? null : body.getName();
        if (name == null || name.isBlank()){ throw new BizException("名称不能为空"); }
        apiKeyService.updateInfo(id, name.trim(), parseExpire(body.getExpireAt()));
        return ResultJson.ok(new ApiKeyUpdateVo(id, name.trim()));
    }

    public ResultJson<ApiKeyToggleVo> setDisabled(String id, ApiKeyToggleRequest body) {
        boolean disabled = body != null && Boolean.TRUE.equals(body.getDisabled());
        apiKeyService.setDisabled(id, disabled);
        return ResultJson.ok(new ApiKeyToggleVo(id, disabled, null));
    }

    public ResultJson<ApiKeyToggleVo> setMcpEnabled(String id, ApiKeyToggleRequest body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.getMcpEnabled());
        apiKeyService.setMcpEnabled(id, enabled);
        return ResultJson.ok(new ApiKeyToggleVo(id, null, enabled));
    }

    public ResultJson<ApiKeyRotatedVo> rotate(String id) {
        return ResultJson.ok(apiKeyService.rotate(id));
    }

    public ResultJson<ApiKeyIdVo> delete(String id) {
        apiKeyService.delete(id);
        return ResultJson.ok(new ApiKeyIdVo(id));
    }

    /** 单把 Key 的配额与用量只读视图（仅创建者可见；与 /v1/me 的 quotas[] 同口径）。 */
    public ResultJson<ApiKeyQuotaVo> quota(String id) {
        ApiKey key = apiKeyService.getOwned(id);
        return ResultJson.ok(new ApiKeyQuotaVo(key.getId(), key.getName(), key.getKeyPrefix(),
                configService.getBoolean("ratelimit.enabled", false),
                openApiMeWebService.quotasFor(key.getId(), key)));
    }

    public ResultJson<ApiKeyInsightsVo> insights(int days) {
        return ResultJson.ok(funnelService.insights(days));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static LocalDateTime parseExpire(String s) {
        if (s == null || s.isBlank()){ return null; }
        String v = s.trim();
        try {
            if (v.length() == 10){ return LocalDate.parse(v).atTime(23, 59, 59); }
            return LocalDateTime.parse(v.length() == 16 ? v + ":00" : v);
        } catch (Exception e) {
            throw new BizException("过期时间格式应为 yyyy-MM-dd 或 yyyy-MM-ddTHH:mm");
        }
    }
}
