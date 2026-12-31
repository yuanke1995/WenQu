package com.wenqu.ai.quota;

/**
 * 配额主体：限流与并发配额的统一归属维度（口径见 design/plans/配额与限流体系详细设计.md §4.1）。
 *
 * <p>API Key 通道一律归 {@code api_key:{keyId}}，不与代表账号的 {@code user:{uid}} 共桶；
 * 登录用户归 {@code user:{uid}}；游客分享归 {@code share:{shareId}}；系统任务归 {@code system:{name}}。
 *
 * <p>本记录只管「算在谁头上」，不决定权限与数据归属——那是 {@code actAsUid} 的事。
 */
public record QuotaSubject(String type, String id) {

    public static final String USER = "user";
    public static final String API_KEY = "api_key";
    public static final String SHARE = "share";
    public static final String SYSTEM = "system";

    public static QuotaSubject user(String uid) {
        return new QuotaSubject(USER, uid);
    }

    public static QuotaSubject apiKey(String apiKeyId) {
        return new QuotaSubject(API_KEY, apiKeyId);
    }

    public static QuotaSubject share(String shareId) {
        return new QuotaSubject(SHARE, shareId);
    }

    public static QuotaSubject system(String name) {
        return new QuotaSubject(SYSTEM, name);
    }

    /** 限流桶里的身份段（{@code type:id}）。 */
    public String identity() {
        return type + ":" + id;
    }
}
