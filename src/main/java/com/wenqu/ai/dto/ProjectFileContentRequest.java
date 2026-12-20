package com.wenqu.ai.dto;

import lombok.Data;

/** 保存工作区文件文本请求。 */
@Data
public class ProjectFileContentRequest {
    private String path;
    private String content;
}
