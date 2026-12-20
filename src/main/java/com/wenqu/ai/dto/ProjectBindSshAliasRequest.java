package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 绑定本机 OpenSSH 别名与远端目录请求。 */
@Data
public class ProjectBindSshAliasRequest {
    private String executorId;
    private String sshAlias;
    private List<ProjectRootRequest> roots;
}
