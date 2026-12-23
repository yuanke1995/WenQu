package com.wenqu.ai.vo.protocol;

/** 开放运行产物条目。 */
public record OpenRunArtifactVo(
        String id,
        String name,
        String filename,
        String kind,
        String preview,
        String ext,
        Integer size,
        String createdAt,
        String downloadUrl,
        int expiresInSeconds) {
}
