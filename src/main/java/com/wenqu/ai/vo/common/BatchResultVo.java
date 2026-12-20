package com.wenqu.ai.vo.common;

import java.util.List;

/** 批量操作结果：成功 id 清单 + 逐条失败原因（部分成功是批量的固有语义）。 */
public record BatchResultVo(List<String> succeeded, List<BatchFailureVo> failed) {
}
