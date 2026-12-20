package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 绑定本机 OpenSSH 别名与远端目录请求。 */
@Data
@Schema(description = "工作区绑定 SSH 别名请求")
public class ProjectBindSshAliasRequest {
    @Schema(description = "执行器 ID（SSH 通道须经执行器）")
    private String executorId;
    @Schema(description = "SSH 别名")
    private String sshAlias;
    @Schema(description = "授权根目录清单 [{path,alias}]")
    private List<ProjectRootRequest> roots;
}
