package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

/** 手册篇目正文。 */
@Schema(description = "手册篇目正文（优先取随包源文件，回落到库内块拼接）")
public record ManualContentVo(
        @Schema(description = "篇目 ID") String id,
        @Schema(description = "源文件名") String fileName,
        @Schema(description = "展示标题") String title,
        @Schema(description = "入库状态：0=生效 2=解析中 3=解析失败") Integer status,
        @Schema(description = "解析失败原因（成功时为空）") String failReason,
        @Schema(description = "正文是否取自随包源文件（false=由库内块拼接）") boolean fromSource,
        @Schema(description = "正文全文（取不到时为空串）") String content) {
}
