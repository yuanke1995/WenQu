package com.wenqu.ai.dto;
import lombok.Data;
/** 采样池标注并回流评测集请求。 */
@Data
public class TraceLabelRequest {
    private Object knowledgeIds;
    private Object note;
}
