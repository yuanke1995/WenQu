package com.wenqu.ai.service.configapi;

import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.dto.ConfigProbeRequest;
import com.wenqu.ai.dto.ConfigResetRequest;
import com.wenqu.ai.dto.ConfigUpdateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.ConnectivityProbeService;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import com.wenqu.ai.service.user.UserConfigService;
import com.wenqu.ai.vo.config.ConfigDriftVo;
import com.wenqu.ai.vo.config.ConfigItemVo;
import com.wenqu.ai.vo.config.ConfigKeywordVo;
import com.wenqu.ai.vo.config.ConfigTraceVo;
import com.wenqu.ai.vo.provider.ProviderProbeVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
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

    public ResultJson<ConfigTraceVo> trace(String keys, String uid, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "config:read")) {
            return ResultJson.error("配置来源追踪仅管理员可查看");
        }
        ConfigDriftVo drift = configService.driftReport();
        List<ConfigItemVo> items = new ArrayList<>();
        for (String key : splitKeys(keys)) {
            ConfigService.Resolution r = configService.resolve(key);
            items.add(new ConfigItemVo(
                    key,
                    mask(key, r.value()),
                    r.layer().name(),
                    ConfigService.layerText(r.layer()),
                    r.type(),
                    mask(key, r.seed()),
                    configService.hasStoredRow(key),
                    configSchemaService.isEditable(key),
                    r.invalid(),
                    uid != null && !uid.isBlank()
                            ? mask(key, userConfigService.personalValue(uid, key)) : null));
        }
        return ResultJson.ok(new ConfigTraceVo(
                drift.liveKeys(), drift.definedNotInDefaults(), drift.defaultsWithoutRow(),
                drift.invalidStoredValues(), drift.relaxedDefMismatch(), items));
    }

    public ResultJson<ConfigKeywordVo> checkKeyword() {
        return ResultJson.ok(new ConfigKeywordVo(keywordIndexService.checkAvailable()));
    }

    public ResultJson<ProviderProbeVo> probe(ConfigProbeRequest body) {
        String group = body == null ? null : body.getGroup();
        if (group == null || group.isBlank()) {
            return ResultJson.error(400, "缺少 group（chat/vision/embedding/rerank/keyword/sandbox/webSearch）");
        }
        return ResultJson.ok(connectivityProbeService.probe(group, body.getBaseUrl(),
                body.getApiKey(), body.getModel(), body.getPath()));
    }

    public ResultJson<Map<String, String>> updateConfig(ConfigUpdateRequest body) {
        try {
            Map<String, String> updated = configService.update(body == null ? Map.of() : body.toMap());
            return ResultJson.ok(updated, "配置已保存并生效");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (Exception e) {
            return ResultJson.error(500, "保存失败: " + e.getMessage());
        }
    }

    public ResultJson<Map<String, String>> resetGroup(ConfigResetRequest body) {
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
        if (keys == null || keys.isBlank()){ return List.of(); }
        List<String> out = new ArrayList<>();
        for (String k : keys.split("[,，\\s]+")) {
            String v = k.trim();
            if (!v.isEmpty() && !out.contains(v)){ out.add(v); }
        }
        return out;
    }

    private static String mask(String key, String value) {
        if (value == null){ return ""; }
        boolean sensitive = key.endsWith(".apiKey") || key.endsWith(".clientSecret")
                || key.endsWith(".token") || key.endsWith("Password");
        if (!sensitive){ return value; }
        return value.length() <= 4 ? "" : "****" + value.substring(value.length() - 4);
    }
}
