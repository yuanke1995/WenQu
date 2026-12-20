package com.wenqu.ai.dto;

import lombok.Data;

/** 租户管理端请求体：开通/启停/成员归属/套餐/自动开通/品牌共用（按端点取所需字段）。 */
@Data
public class TenantManageRequest {
    private String id;
    private String name;
    private String contact;
    private String note;
    private String plan;
    private String domain;
    private Boolean enabled;
    private String uid;
    private String tenantId;
    private String domains;
    private String brandName;
    private String brandLogo;
    private String brandColor;
    private String loginHint;
}
