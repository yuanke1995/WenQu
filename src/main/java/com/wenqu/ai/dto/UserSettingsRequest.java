package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 保存个人偏好请求：扁平 {配置键: 值}。 */
@Schema(description = "个人设置请求（只更新出现过的字段）")
public class UserSettingsRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return new LinkedHashMap<>(values);
    }
}
