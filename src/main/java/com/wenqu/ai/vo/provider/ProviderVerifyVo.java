package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 供应商主动核验结果。
 * <p>在途跳过分支只回 providerId/name/verifyStatus + {@code skipped=true}，
 * 其余字段按 {@code NON_NULL} 省略——与改造前逐键一致。
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
@Schema(description = "供应商主动核验结果（在途跳过分支只回前 3 个键 + skipped）")
public record ProviderVerifyVo(
        @Schema(description = "供应商 ID")
        String providerId,
        @Schema(description = "供应商名称")
        String name,
        @Schema(description = "核验结果：ok=可达 unreachable=网络不通 rejected=网关拒绝 expired=额度不足 unsupported=网关不提供 /v1/models")
        String verifyStatus,
        @Schema(description = "核验往返耗时（毫秒；跳过分支不返回）")
        Integer lastVerifyMs,
        @Schema(description = "失败原因摘要（ok 或跳过分支不返回）")
        String verifyMessage,
        @Schema(description = "是否因已有核验在途而跳过（正常核验不返回该键）")
        Boolean skipped) {
}
