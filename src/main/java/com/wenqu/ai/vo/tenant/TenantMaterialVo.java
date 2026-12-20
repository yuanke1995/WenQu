package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 申请材料条目（上传返回与申请单材料列表共用）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantMaterialVo(String name, String path, Long size, String url) {
}
