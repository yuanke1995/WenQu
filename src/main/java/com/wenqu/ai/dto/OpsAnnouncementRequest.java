package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 公告发布/更新请求。 */
@Data
@Schema(description = "平台公告发布/更新请求（字段为 Object 以兼容表单与 JSON 两种提交形态）")
public class OpsAnnouncementRequest {
    @Schema(description = "公告 ID（省略=新建，给出=更新该公告）")
    private Object id;
    @Schema(description = "标题（必填，横幅主文本）")
    private Object title;
    @Schema(description = "正文")
    private Object content;
    @Schema(description = "正文格式：plain=纯文本 markdown=Markdown（省略=plain）")
    private Object contentFormat;
    @Schema(description = "级别：info=通知 warn=警示 danger=紧急（省略=info）")
    private Object level;
    @Schema(description = "展示对象：all=全员 department=指定部门 role=指定角色（省略=all）")
    private Object audienceType;
    @Schema(description = "展示对象 ID 清单（部门 ID / 角色 code；可传数组或逗号串）")
    private Object audienceIds;
    @Schema(description = "生效开始（yyyy-MM-ddTHH:mm:ss 或 yyyy-MM-dd；省略=发布时间起）")
    private Object startTime;
    @Schema(description = "生效结束（省略=直到手动下线）")
    private Object endTime;
    @Schema(description = "发布状态：1=发布中 0=下线（省略=1）")
    private Object enabled;
    @Schema(description = "归属租户（仅平台级管理员可跨租户指定；省略=本租户）")
    private Object tenantId;
}
