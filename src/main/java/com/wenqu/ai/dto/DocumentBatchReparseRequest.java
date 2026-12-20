package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 批量重解析请求体：ids 可空（配合 kbId 按库表格文档筛选）。 */
@Data
public class DocumentBatchReparseRequest {

    private List<String> ids;
    private String kbId;
}
