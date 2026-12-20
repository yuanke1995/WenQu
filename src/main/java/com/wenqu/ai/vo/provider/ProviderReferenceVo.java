package com.wenqu.ai.vo.provider;

/** 引用位置（知识库/文档/定时任务/工作流/个人默认/游客分享/会话覆盖）。 */
public record ProviderReferenceVo(
        String kind,
        String label,
        String name,
        String id,
        String hint,
        boolean editable) {
}
