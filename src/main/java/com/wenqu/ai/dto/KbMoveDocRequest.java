package com.wenqu.ai.dto;

import lombok.Data;

/** 移动文档到知识库请求（kbId 空=移回个人默认库）。 */
@Data
public class KbMoveDocRequest {
    private String kbId;
}
