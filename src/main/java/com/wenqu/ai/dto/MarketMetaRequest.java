package com.wenqu.ai.dto;
import lombok.Data;
/** 市场物品展示信息修改请求。 */
@Data
public class MarketMetaRequest {
    private Object summary;
    private Object description;
    private Object tags;
}
