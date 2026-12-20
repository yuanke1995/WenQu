package com.wenqu.ai.vo.provider;

import java.util.List;

/** 模型矩阵分组（同一裸模型名跨供应商的同源登记）。 */
public record ProviderMatrixGroupVo(String modelId, List<ProviderMatrixEntryVo> entries) {
}
