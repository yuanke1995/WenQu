package com.wenqu.ai.vo.protocol;

import java.util.List;

/** SCIM 错误响应。 */
public record ScimErrorVo(List<String> schemas, String status, String detail) {
}
