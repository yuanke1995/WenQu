package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 用例期望命中项（知识块或文档；missing=已失效）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EvalExpectedTitleVo(String id, String title, Boolean doc, boolean missing) {
}
