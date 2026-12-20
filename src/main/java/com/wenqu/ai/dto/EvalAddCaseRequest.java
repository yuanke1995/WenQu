package com.wenqu.ai.dto;
import lombok.Data;
import java.util.List;
/** 追加单条评估用例请求。 */
@Data
public class EvalAddCaseRequest { private String question; private List<Object> knowledgeIds; }
