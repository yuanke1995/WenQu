package com.wenqu.ai.vo.user;

import com.wenqu.ai.vo.provider.ProviderGroupVo;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 个人偏好（默认模型与长期记忆开关）。 */
@Schema(description = "个人偏好")
public record UserPreferenceVo(
        @Schema(description = "个人默认聊天模型引用（空=跟随系统全局）") String defaultModel,
        @Schema(description = "该模型当前不可用的原因文案（可用或未设置时为空串）") String defaultModelIssue,
        @Schema(description = "用户级长期记忆自动提炼开关（历史行缺省视为开）") boolean memoryEnabled,
        @Schema(description = "可用聊天模型清单（按供应商分组，选择器数据源）") List<ProviderGroupVo> models) {
}
