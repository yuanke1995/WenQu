package com.wenqu.ai.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 知识块启停请求：0=生效，1=停用。 */
@Data
public class KnowledgeStatusRequest {

    @NotNull(message = "非法状态（0=生效, 1=停用）")
    @Min(value = 0, message = "非法状态（0=生效, 1=停用）")
    @Max(value = 1, message = "非法状态（0=生效, 1=停用）")
    private Integer status;
}
