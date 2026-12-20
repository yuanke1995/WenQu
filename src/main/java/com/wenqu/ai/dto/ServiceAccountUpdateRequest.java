package com.wenqu.ai.dto;

import lombok.Getter;

/** 编辑服务账号请求（记录 expireAt 是否出现以区分“不改”与“清空为永久”）。 */
@Getter
public class ServiceAccountUpdateRequest {
    private Object name;
    private Object description;
    private Object status;
    private Object expireAt;
    private boolean expireAtPresent;

    public void setName(Object name) { this.name = name; }
    public void setDescription(Object description) { this.description = description; }
    public void setStatus(Object status) { this.status = status; }
    public void setExpireAt(Object expireAt) {
        this.expireAt = expireAt;
        this.expireAtPresent = true;
    }
}
