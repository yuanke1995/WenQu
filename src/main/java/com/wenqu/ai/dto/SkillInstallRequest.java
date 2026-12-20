package com.wenqu.ai.dto;

import lombok.Data;

/** 从 URL 安装技能请求体：url/name/overwrite。 */
@Data
public class SkillInstallRequest {

    private String url;
    private String name;
    private Boolean overwrite;
}
