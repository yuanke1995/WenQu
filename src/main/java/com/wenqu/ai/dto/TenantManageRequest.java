package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 租户管理端请求体：开通/启停/成员归属/套餐/自动开通/品牌共用（按端点取所需字段）。 */
@Data
@Schema(description = "租户管理请求（开通/启停/成员归属/套餐/品牌/自动开通共用）")
public class TenantManageRequest {
    @Schema(description = "租户标识（小写字母数字-_，2-32 位，直接作为数据归属标识）")
    private String id;
    @Schema(description = "租户显示名")
    private String name;
    @Schema(description = "联系人")
    private String contact;
    @Schema(description = "备注")
    private String note;
    @Schema(description = "套餐档位：trial=试用 standard=标准 dedicated=专属")
    private String plan;
    @Schema(description = "企业域名（用于子域识别登录品牌与自动开通白名单匹配）")
    private String domain;
    @Schema(description = "启停：true=启用 false=停用（省略=启用）")
    private Boolean enabled;
    @Schema(description = "要变更归属的成员账号")
    private String uid;
    @Schema(description = "目标租户标识")
    private String tenantId;
    @Schema(description = "自动开通的域名白名单（逗号分隔）")
    private String domains;
    @Schema(description = "登录页品牌名（空串=恢复默认）")
    private String brandName;
    @Schema(description = "登录页品牌图标地址（空串=恢复默认）")
    private String brandLogo;
    @Schema(description = "登录页主题色（空串=恢复默认）")
    private String brandColor;
    @Schema(description = "登录页提示文案（空串=恢复默认）")
    private String loginHint;
}
