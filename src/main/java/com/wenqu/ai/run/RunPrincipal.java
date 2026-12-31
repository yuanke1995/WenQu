package com.wenqu.ai.run;

/** Run 主体：用户、API Key 或系统任务；配额按 type+id 隔离。 */
public record RunPrincipal(String type, String id) {

    public static final String USER = "user";
    public static final String API_KEY = "api_key";
    public static final String SHARE = "share";
    public static final String SYSTEM = "system";

    public static RunPrincipal user(String uid) {
        return new RunPrincipal(USER, uid);
    }

    public static RunPrincipal apiKey(String apiKeyId) {
        return new RunPrincipal(API_KEY, apiKeyId);
    }

    public static RunPrincipal share(String shareId) {
        return new RunPrincipal(SHARE, shareId);
    }

    public static RunPrincipal system(String owner) {
        return new RunPrincipal(SYSTEM, owner);
    }
}
