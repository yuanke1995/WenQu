package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import java.util.List;
import java.util.Map;

/** 同步运行评估请求（兼容旧接口）。 */
@Data
@Schema(description = "同步运行检索评估请求（旧版兼容接口）")
public class EvalRunRequest {
    @Schema(description = "只跑这些用例（空=评估集全部用例）")
    private List<Object> caseIds;
    @Schema(description = "参数组清单 [{name,mode,vectorWeight,keywordWeight,vecThreshold,"
            + "keywordLimit,topK,rerankEnabled,lowConfidencePolicy,top1Floor}]（空=当前配置一组）")
    private List<Map<String, Object>> groups;
    @Schema(description = "参与统计的 k 值（空=[5,10,20]）")
    private List<Object> kList;
}
