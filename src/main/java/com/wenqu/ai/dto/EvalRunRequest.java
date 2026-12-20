package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
import java.util.Map;
/** 同步运行评估请求（兼容旧接口）。 */
@Data
public class EvalRunRequest {
    private List<Object> caseIds;
    private List<Map<String, Object>> groups;
    private List<Object> kList;
}
