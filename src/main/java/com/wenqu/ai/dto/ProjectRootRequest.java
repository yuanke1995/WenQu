package com.wenqu.ai.dto;

import lombok.Data;

/** 工作区源文件夹项：绝对路径 + 可选显示别名。 */
@Data
public class ProjectRootRequest {
    private String path;
    private String alias;
}
