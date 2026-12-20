package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
/** 启动答案级评测请求。 */
@Data
public class EvalAnswerRunRequest { private Object caseCount; private List<Object> caseIds; }
