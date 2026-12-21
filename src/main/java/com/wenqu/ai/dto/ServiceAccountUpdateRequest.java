package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Getter;

/** 编辑服务账号请求（记录 expireAt 是否出现以区分“不改”与“清空为永久”）。 */
@Getter
@Schema(description = "更新服务账号请求")
public class ServiceAccountUpdateRequest {
    @Schema(description = "账号名称")
    private Object name;
    @Schema(description = "用途说明")
    private Object description;
    @Schema(description = "状态：1=启用 0=停用")
    private Object status;
    @Schema(description = "过期时刻（空=永不过期）")
    private Object expireAt;
    @Schema(description = "请求体中是否显式出现 expireAt 键（区分「未传」与「传空清除」）")
    private boolean expireAtPresent;

    public void setName(Object name) { this.name = name; }

    public void setDescription(Object description) { this.description = description; }

    public void setStatus(Object status) { this.status = status; }

    public void setExpireAt(Object expireAt) {
        this.expireAt = expireAt;
        this.expireAtPresent = true;
    }
}
