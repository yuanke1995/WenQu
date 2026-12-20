package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 从 URL 安装技能请求体：url/name/overwrite。 */
@Data
@Schema(description = "从 URL 安装技能请求")
public class SkillInstallRequest {

    @Schema(description = "技能包地址（http/https 公网）")
    private String url;
    @Schema(description = "技能名（空=从包内读取）")
    private String name;
    @Schema(description = "同名是否覆盖")
    private Boolean overwrite;
}
