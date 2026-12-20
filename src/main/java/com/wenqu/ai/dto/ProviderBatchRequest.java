package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 供应商批量操作请求（ids；批量启停另带 enabled）。 */
@Data
public class ProviderBatchRequest {
    private List<String> ids;
    private Boolean enabled;
}
