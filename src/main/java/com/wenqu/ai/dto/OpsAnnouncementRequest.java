package com.wenqu.ai.dto;
import lombok.Data;
/** 公告发布/更新请求。 */
@Data
public class OpsAnnouncementRequest {
    private Object id;
    private Object title;
    private Object content;
    private Object contentFormat;
    private Object level;
    private Object audienceType;
    private Object audienceIds;
    private Object startTime;
    private Object endTime;
    private Object enabled;
    private Object tenantId;
}
