package com.wenqu.ai.dto;
import lombok.Data;
/** 保存某模型思考档位请求。 */
@Data
public class ThinkLevelRequest {
    private Object model;
    private Object level;
}
