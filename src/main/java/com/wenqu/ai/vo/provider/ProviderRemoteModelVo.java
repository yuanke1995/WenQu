package com.wenqu.ai.vo.provider;

/** 远程拉取的模型候选（不入库，供导入预填）。 */
public record ProviderRemoteModelVo(
        String modelId,
        String guessedType,
        boolean guessVisionCapable,
        Integer contextWindow,
        Integer maxOutput,
        boolean exists) {
}
