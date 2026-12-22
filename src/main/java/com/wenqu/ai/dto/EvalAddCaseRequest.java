package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 追加单条评估用例请求。 */
@Schema(description = "追加单条评估用例请求（差评回流）")
@Data
public class EvalAddCaseRequest  {
    @Schema(description = "问题原文（必填）")
    private String question;
    @Schema(description = "期望命中的知识块 ID 清单（失效的自动剔除）")
    private List<Object> knowledgeIds;
}
