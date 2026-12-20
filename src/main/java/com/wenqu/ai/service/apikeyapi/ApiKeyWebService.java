package com.wenqu.ai.service.apikeyapi;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ApiKeyCreateRequest;
import com.wenqu.ai.dto.ApiKeyScopesRequest;
import com.wenqu.ai.dto.ApiKeyToggleRequest;
import com.wenqu.ai.dto.ApiKeyUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.UsageLogMapper;
import com.wenqu.ai.openapi.OpenApiRegistry;
import com.wenqu.ai.service.ApiKeyService;
import com.wenqu.ai.service.openapi.OpenApiFunnelService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** API Key 管理接口编排：用量小计聚合、请求解析与过期时间校验。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyWebService {

    private final UsageLogMapper usageLogMapper;
    private final ApiKeyService apiKeyService;
    private final OpenApiRegistry openApiRegistry;
    private final OpenApiFunnelService funnelService;

    public ResultJson list() {
        List<?> rows = apiKeyService.list();
        Map<String, Map<String, Object>> usage = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : usageLogMapper.statApiKeyUsage(
                    RequestUser.uid(), LocalDateTime.now().minusDays(30))) {
                Object k = r.get("k");
                if (k != null) usage.put(String.valueOf(k), r);
            }
        } catch (Exception e) {
            log.warn("[API-KEY] 用量小计聚合失败（列表照常返回）: {}", e.getMessage());
        }
        JSONArray out = new JSONArray();
        for (Object row : rows) {
            JSONObject o = (JSONObject) JSON.toJSON(row);
            Object id = o.get("id");
            Map<String, Object> u = id == null ? null : usage.get(String.valueOf(id));
            o.put("usage30dCalls", u == null ? 0 : ((Number) u.getOrDefault("c", 0)).intValue());
            o.put("usage30dTokens", u == null ? 0L : ((Number) u.getOrDefault("t", 0L)).longValue());
            out.add(o);
        }
        return ResultJson.ok(out);
    }

    public ResultJson create(ApiKeyCreateRequest body) {
        String name = str(body == null ? null : body.getName());
        LocalDateTime expireAt = parseExpire(str(body == null ? null : body.getExpireAt()));
        List<String> scopes = ApiKeyService.normalizeScopes(body == null ? null : body.getScopes());
        return ResultJson.ok(apiKeyService.create(name, expireAt, RequestUser.uid(), scopes));
    }

    public ResultJson setScopes(String id, ApiKeyScopesRequest body) {
        List<String> scopes = ApiKeyService.normalizeScopes(body == null ? null : body.getScopes());
        apiKeyService.updateScopes(id, scopes);
        return ResultJson.ok(Map.of("id", id, "scopes",
                scopes == null || scopes.isEmpty() ? ApiKeyService.DEFAULT_SCOPES : scopes));
    }

    public ResultJson scopes() {
        return ResultJson.ok(Map.of(
                "all", ApiKeyService.ALL_SCOPES,
                "default", ApiKeyService.DEFAULT_SCOPES,
                "endpoints", openApiRegistry.scopeEndpoints()));
    }

    public ResultJson reveal(String id) {
        return ResultJson.ok(Map.of("apiKey", apiKeyService.reveal(id)));
    }

    public ResultJson update(String id, ApiKeyUpdateRequest body) {
        String name = body == null ? null : body.getName();
        if (name == null || name.isBlank()) throw new BizException("名称不能为空");
        apiKeyService.updateInfo(id, name.trim(), parseExpire(body.getExpireAt()));
        return ResultJson.ok(Map.of("id", id, "name", name.trim()));
    }

    public ResultJson setDisabled(String id, ApiKeyToggleRequest body) {
        boolean disabled = body != null && Boolean.TRUE.equals(body.getDisabled());
        apiKeyService.setDisabled(id, disabled);
        return ResultJson.ok(Map.of("id", id, "disabled", disabled));
    }

    public ResultJson setMcpEnabled(String id, ApiKeyToggleRequest body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.getMcpEnabled());
        apiKeyService.setMcpEnabled(id, enabled);
        return ResultJson.ok(Map.of("id", id, "mcpEnabled", enabled));
    }

    public ResultJson rotate(String id) {
        return ResultJson.ok(apiKeyService.rotate(id));
    }

    public ResultJson delete(String id) {
        apiKeyService.delete(id);
        return ResultJson.ok(Map.of("id", id));
    }

    public ResultJson insights(int days) {
        return ResultJson.ok(funnelService.insights(days));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static LocalDateTime parseExpire(String s) {
        if (s == null || s.isBlank()) return null;
        String v = s.trim();
        try {
            if (v.length() == 10) return LocalDate.parse(v).atTime(23, 59, 59);
            return LocalDateTime.parse(v.length() == 16 ? v + ":00" : v);
        } catch (Exception e) {
            throw new BizException("过期时间格式应为 yyyy-MM-dd 或 yyyy-MM-ddTHH:mm");
        }
    }
}
