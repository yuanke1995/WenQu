package com.wenqu.ai.dto;
import lombok.Data;
/** 菜单新建/编辑请求。 */
@Data
public class MenuSaveRequest {
    private Object parentId;
    private Object name;
    private Object icon;
    private Object path;
    private Object sortOrder;
    private Object visible;
    private Object renderAs;
}
