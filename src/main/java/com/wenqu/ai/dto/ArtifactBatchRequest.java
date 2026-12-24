package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 产物批量操作请求（批量移动带 workspaceId；删除/下载/换签仅用 ids）。 */
@Data
@Schema(description = "产物批量操作请求")
public class ArtifactBatchRequest {
    @Schema(description = "产物 ID 清单（批量下载时单次 ≤50 个）")
    private List<String> ids;
    @Schema(description = "目标工作区 ID（空串或 __none__=摘掉归属）")
    private String workspaceId;
}
