package com.wenqu.ai.dto;

/** 上传/网页导入的公共可选参数（multipart 表单/查询参数在 Controller 显式绑定后装入）。 */
public record DocumentUploadRequest(String description, String kbId, String visionRef, boolean force) {
}
