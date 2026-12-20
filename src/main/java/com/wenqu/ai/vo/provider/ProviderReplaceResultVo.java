package com.wenqu.ai.vo.provider;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 引用批量替换结果。
 * <p>失败分支（目标不可用）只有 {@code error} 一个键；成功分支带 replaced/failed/remaining。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProviderReplaceResultVo(
        String error,
        List<ProviderReplaceItemVo> replaced,
        List<ProviderReplaceItemVo> failed,
        Integer remaining) {

    /** 失败分支：目标不存在 / 与来源相同。 */
    public static ProviderReplaceResultVo error(String message) {
        return new ProviderReplaceResultVo(message, null, null, null);
    }
}
