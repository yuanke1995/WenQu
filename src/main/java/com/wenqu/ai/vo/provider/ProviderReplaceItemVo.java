package com.wenqu.ai.vo.provider;

/** 引用批量替换的逐条结果（成功带新引用，失败带原因）。 */
public record ProviderReplaceItemVo(String kind, String name, String newRef, String error) {
}
