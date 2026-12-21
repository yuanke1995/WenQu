package com.wenqu.ai.vo.provider;

/** 新建/更新供应商的参数包（归属、网关、路径、启停与排序等字段）。 */
public record ProviderSaveCmd(String id, String name, String icon, String baseUrl, String rawApiKey,
                              String completionsPath, String embeddingsPath, String apiType,
                              Boolean enabled, String remark, Integer sortOrder, String operator) {
}
