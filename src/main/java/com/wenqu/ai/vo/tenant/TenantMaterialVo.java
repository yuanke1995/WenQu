package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 申请材料条目（上传返回与申请单材料列表共用）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "申请材料条目（上传返回与申请单材料列表共用）")
public record TenantMaterialVo(
        @Schema(description = "原始文件名") String name,
        @Schema(description = "服务端存储路径（入库值）") String path,
        @Schema(description = "文件字节数") Long size,
        @Schema(description = "带签名的可访问地址（会过期，每次读取重新签名）") String url) {
}
