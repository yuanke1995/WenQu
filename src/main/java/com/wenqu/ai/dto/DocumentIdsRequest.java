package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 文档批量操作请求体：ids 为空/缺省时按空列表处理。 */
@Data
@Schema(description = "文档 ID 清单请求")
public class DocumentIdsRequest {

    @Schema(description = "文档 ID 清单")
    private List<String> ids;
}
