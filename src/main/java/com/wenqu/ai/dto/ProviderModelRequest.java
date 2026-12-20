package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 批量保存供应商模型条目（全量同步语义；字段透传给 ModelEntryMapper）。 */
@Data
@Schema(description = "供应商模型登记项（批量保存时全量同步；字段为 Object 以兼容 JSON 多形态）")
public class ProviderModelRequest {
    @Schema(description = "模型 ID（必填；供应商下唯一）")
    private String modelId;
    @Schema(description = "显示名（空=用 modelId）")
    private String displayName;
    @Schema(description = "模型类型：chat/vision/embedding/rerank/audio/omni/ocr/other")
    private String modelType;
    @Schema(description = "图片理解能力三态：1=支持 0=不支持 auto=自动判定")
    private Object visionCapable;
    @Schema(description = "工具调用能力三态：1=支持 0=不支持 auto=自动判定")
    private Object toolCapable;
    @Schema(description = "思考能力：auto/none/switchable/always")
    private Object thinking;
    @Schema(description = "支持的思考强度档位数组（如 [low,medium,high]）")
    private Object reasoningLevels;
    @Schema(description = "默认思考强度（须在档位内）")
    private Object defaultReasoningLevel;
    @Schema(description = "思考参数映射覆盖项 {dialect,effort,budget}（缺省段跟随内置表）")
    private Object reasoningParams;
    @Schema(description = "上下文窗口 tokens（空=用全局默认）")
    private Object contextWindow;
    @Schema(description = "最大输出 tokens")
    private Object maxOutput;
    @Schema(description = "是否启用（省略=启用）")
    private Object enabled;

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("modelId", modelId);
        m.put("displayName", displayName);
        m.put("modelType", modelType);
        m.put("visionCapable", visionCapable);
        m.put("toolCapable", toolCapable);
        m.put("thinking", thinking);
        m.put("reasoningLevels", reasoningLevels);
        m.put("defaultReasoningLevel", defaultReasoningLevel);
        m.put("reasoningParams", reasoningParams);
        m.put("contextWindow", contextWindow);
        m.put("maxOutput", maxOutput);
        m.put("enabled", enabled);
        return m;
    }
}
