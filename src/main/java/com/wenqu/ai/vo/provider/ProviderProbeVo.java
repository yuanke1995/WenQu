package com.wenqu.ai.vo.provider;

/** 连通性探测结果（先测后存）。 */
public record ProviderProbeVo(boolean available, long latencyMs, String detail) {
}
