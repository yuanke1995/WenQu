package com.wenqu.ai.vo.protocol;

/** SCIM bulk 能力声明。 */
public record ScimBulkSupportVo(boolean supported, int maxOperations, int maxPayloadSize) {
}
