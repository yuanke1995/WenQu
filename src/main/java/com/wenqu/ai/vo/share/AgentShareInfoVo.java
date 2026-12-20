package com.wenqu.ai.vo.share;

import io.swagger.v3.oas.annotations.media.Schema;

/** 智能体分享页公开信息与游客侧限制。 */
@Schema(description = "智能体分享页公开信息与游客侧上传/提问限制")
public record AgentShareInfoVo(
        @Schema(description = "智能体名称") String name,
        @Schema(description = "智能体简介") String description,
        @Schema(description = "智能体图标") String icon,
        @Schema(description = "是否内置智能体") boolean isBuiltin,
        @Schema(description = "是否允许游客发图") boolean guestImages,
        @Schema(description = "是否允许游客传附件") boolean guestFiles,
        @Schema(description = "单条消息最多图片数") int maxImages,
        @Schema(description = "单张图片大小上限（MB）") int maxImageMb,
        @Schema(description = "单条消息最多附件数") int maxAttachments,
        @Schema(description = "单个附件大小上限（MB）") int maxAttachmentMb,
        @Schema(description = "单次提问字数上限") int maxQuestionChars) {
}
