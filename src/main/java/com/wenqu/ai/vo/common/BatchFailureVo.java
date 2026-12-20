package com.wenqu.ai.vo.common;

/** 批量操作中的单条失败记录（id/name/error）。 */
public record BatchFailureVo(String id, String name, String error) {
}
