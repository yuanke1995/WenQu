package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/** 通知列表查询参数（GET /notification 的 query 参数对象：Spring 按名字绑定，HTTP 契约不变）。 */
@Data
@Schema(description = "通知列表查询参数")
public class NotificationQuery {
    @Schema(description = "每页条数（默认 50）")
    private int limit = 50;
    @Schema(description = "按类型过滤（单值）")
    private String type;
    @Schema(description = "按类型过滤（多值）")
    private List<String> types;
    @Schema(description = "关键词")
    private String q;
    @Schema(description = "只看未读")
    private Boolean unreadOnly;
    @Schema(description = "游标分页（0=首页）")
    private long cursor = 0;
}
