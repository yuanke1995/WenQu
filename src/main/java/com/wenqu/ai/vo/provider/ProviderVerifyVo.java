package com.wenqu.ai.vo.provider;

/**
 * 供应商主动核验结果。
 * <p>在途跳过分支只回 providerId/name/verifyStatus + {@code skipped=true}，
 * 其余字段按 {@code NON_NULL} 省略——与改造前逐键一致。
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
public record ProviderVerifyVo(
        String providerId,
        String name,
        String verifyStatus,
        Integer lastVerifyMs,
        String verifyMessage,
        Boolean skipped) {
}
