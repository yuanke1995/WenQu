package com.wenqu.ai.vo.user;

import java.util.List;
import com.wenqu.ai.vo.provider.ProviderGroupVo;
import io.swagger.v3.oas.annotations.media.Schema;

/** 个人偏好（默认模型与长期记忆开关）。 */
@Schema(description = "个人偏好")
public record UserPreferenceVo(
        @Schema(description = "个人默认聊天模型引用（空=跟随系统全局）") String defaultModel,
        @Schema(description = "该模型当前不可用的原因文案（可用或未设置时为空串）") String defaultModelIssue,
        @Schema(description = "用户级长期记忆自动提炼开关（历史行缺省视为开）") boolean memoryEnabled,
        @Schema(description = "会话自动归档开关（个人偏好，历史行缺省视为关）") boolean autoArchiveEnabled,
        @Schema(description = "会话自动归档的不活跃天数（可选 3/7/15/30；未设置视为 7）") int autoArchiveDays,
        @Schema(description = "可用聊天模型清单（按供应商分组，选择器数据源）") List<ProviderGroupVo> models) {
}
