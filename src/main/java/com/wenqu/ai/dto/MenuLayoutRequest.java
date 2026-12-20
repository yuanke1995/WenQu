package com.wenqu.ai.dto;
import lombok.Data;
/** 个人侧栏布局保存请求。 */
@Data
public class MenuLayoutRequest {
    private Object order;
    private Object hidden;
    private Object reset;
}
