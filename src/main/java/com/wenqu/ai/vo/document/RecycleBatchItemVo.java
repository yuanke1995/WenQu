package com.wenqu.ai.vo.document;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 文档批量操作的单条结果。 */
@Schema(description = "批量操作单条结果（成功/失败与原因）")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecycleBatchItemVo(
        @Schema(description = "文档 ID") String id,
        @Schema(description = "文档文件名（重解析时带回；批量恢复/删除不返回）") String fileName,
        @Schema(description = "本条是否成功") boolean success,
        @Schema(description = "结果说明或失败原因（成功时可能为空）") String msg) {
}
