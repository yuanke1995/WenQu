package com.wenqu.ai.dto;
import lombok.Data;
/** 追问改写评估请求。 */
@Data
public class EvalFollowupRequest { private String sessionId; private Object maxCases; private String modelRef; }
