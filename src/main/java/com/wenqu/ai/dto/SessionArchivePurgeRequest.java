package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 归档会话批量永久删除请求（归档管理页；ids 空 = 无操作，all=true 删全部归档会话） */
@Data
@Schema(description = "归档会话批量永久删除请求")
public class SessionArchivePurgeRequest {

    @Schema(description = "要永久删除的会话 id 列表（逐条校验归属）")
    private List<String> ids;

    @Schema(description = "true=删除本人名下全部归档会话（「全部永久删除」按钮；忽略 ids）")
    private Boolean all;
}
