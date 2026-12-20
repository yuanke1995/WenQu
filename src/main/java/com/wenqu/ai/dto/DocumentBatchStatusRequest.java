package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 批量启停请求：status 缺省按 0（生效）处理。 */
@Data
public class DocumentBatchStatusRequest {

    private List<String> ids;
    private Integer status;
}
