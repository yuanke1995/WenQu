package com.wenqu.ai.service.configapi;

import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.dto.ConfigProbeRequest;
import com.wenqu.ai.dto.ConfigResetRequest;
import com.wenqu.ai.dto.ConfigUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.service.ConnectivityProbeService;
import com.wenqu.ai.service.KeywordIndexService;
import com.wenqu.ai.service.UserConfigService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 系统配置管理面：读取、来源追踪、保存、恢复默认、关键词引擎与连通性探测。 */
@Service
@RequiredArgsConstructor
public class ConfigAdminFacade {

    private final ConfigService configService;
    private final ConfigSchemaService configSchemaService;
    private final KeywordIndexService keywordIndexService;
    private final ConnectivityProbeService connectivityProbeService;
    private final UserConfigService userConfigService;
    private final AdminGuard adminGuard;

    public ResultJson getConfig() {
        return ResultJson.ok(configService.snapshot());
    }

    public ResultJson schema() {
        return ResultJson.ok(configSchemaService.describe());
    }

    public ResultJson<Map<String, Object>> trace(String keys, String uid, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "config:read")) {
            return ResultJson.error("配置来源追踪仅管理员可查看");
        }
        Map<String, Object> out = new LinkedHashMap<>(configService.driftReport());
        List<Map<String, Object>> items = new ArrayList<>();
        for (String key : splitKeys(keys)) {
            ConfigService.Resolution r = configService.resolve(key);
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("key", key);
            one.put("value", mask(key, r.value()));
            one.put("layer", r.layer().name());
            one.put("layerText", ConfigService.layerText(r.layer()));
            one.put("type", r.type());
            one.put("seed", mask(key, r.seed()));
            one.put("hasRow", configService.hasStoredRow(key));
            one.put("defined", configSchemaService.isEditable(key));
            one.put("invalid", r.invalid());
            if (uid != null && !uid.isBlank()) {
                one.put("userOverride", mask(key, userConfigService.personalValue(uid, key)));
            }
            items.add(one);
        }
        out.put("items", items);
        return ResultJson.ok(out);
    }

    public ResultJson checkKeyword() {
        return ResultJson.ok(Map.of("available", keywordIndexService.checkAvailable()));
    }

    public ResultJson probe(ConfigProbeRequest body) {
        String group = body == null ? null : body.getGroup();
        if (group == null || group.isBlank()) {
            return ResultJson.error(400, "缺少 group（chat/vision/embedding/rerank/keyword/sandbox/webSearch）");
        }
        return ResultJson.ok(connectivityProbeService.probe(group, body.getBaseUrl(),
                body.getApiKey(), body.getModel(), body.getPath()));
    }

    public ResultJson updateConfig(ConfigUpdateRequest body) {
        try {
            Map<String, String> updated = configService.update(body == null ? Map.of() : body.toMap());
            return ResultJson.ok(updated, "配置已保存并生效");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (Exception e) {
            return ResultJson.error(500, "保存失败: " + e.getMessage());
        }
    }

    public ResultJson resetGroup(ConfigResetRequest body) {
        Object raw = body == null ? null : body.getGroups();
        List<String> groups = raw instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
        try {
            Map<String, String> reset = configService.resetDefaults(groups);
            return ResultJson.ok(reset, "已恢复默认");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    private static List<String> splitKeys(String keys) {
        if (keys == null || keys.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String k : keys.split("[,，\\s]+")) {
            String v = k.trim();
            if (!v.isEmpty() && !out.contains(v)) out.add(v);
        }
        return out;
    }

    private static String mask(String key, String value) {
        if (value == null) return "";
        boolean sensitive = key.endsWith(".apiKey") || key.endsWith(".clientSecret")
                || key.endsWith(".token") || key.endsWith("Password");
        if (!sensitive) return value;
        return value.length() <= 4 ? "" : "****" + value.substring(value.length() - 4);
    }
}
