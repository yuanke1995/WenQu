package com.wenqu.ai.vo.ops;

import java.util.List;

/** 批量强制下线结果。 */
public record OpsBatchForceLogoutVo(int successCount, int failCount, List<String> errors) {
}
