package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 文档批量操作请求体：ids 为空/缺省时按空列表处理。 */
@Data
public class DocumentIdsRequest {

    private List<String> ids;
}
