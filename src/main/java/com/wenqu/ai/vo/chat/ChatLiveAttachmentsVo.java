package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 附件仍在有效期内的校验结果。 */
@Schema(description = "附件仍在有效期内的校验结果")
public record ChatLiveAttachmentsVo(
        @Schema(description = "仍可读取的附件 fileId（已过保留期/不存在的不在其中）") List<String> live) {
}
