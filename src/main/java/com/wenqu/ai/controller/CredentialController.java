package com.wenqu.ai.controller;

import com.wenqu.ai.vo.credential.CredentialIdVo;
import com.wenqu.ai.vo.credential.CredentialVo;
import com.wenqu.ai.dto.CredentialRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.credentialapi.CredentialWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 工作流凭据管理接口：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.credentialapi.CredentialWebService。 */
@RestController
@RequestMapping("/api/ai/credential")
@RequiredArgsConstructor
@Tag(name = "工作流凭据", description = "http 节点引用的密钥（个人资产，值加密落库、出参脱敏）")
public class CredentialController {

    private final CredentialWebService webService;

    @Operation(summary = "我的凭据列表", description = "值脱敏为 ****后4位，永不回明文")
    @Permission("credential:read")
    @GetMapping("/list")
    public ResultJson<List<CredentialVo>> list() {
        return webService.list();
    }

    @Operation(summary = "新建凭据", description = "body: {name, value, remark?}；名称同用户内唯一")
    @Permission("credential:write")
    @PostMapping
    public ResultJson<CredentialVo> create(@RequestBody CredentialRequest body) {
        return webService.create(body);
    }

    @Operation(summary = "编辑凭据", description = "body: {name?, value?, remark?}；value 留空或以 **** 开头 = 保持不变")
    @Permission("credential:write")
    @PutMapping("/{id}")
    public ResultJson<CredentialVo> update(@PathVariable("id") String id, @RequestBody CredentialRequest body) {
        return webService.update(id, body);
    }

    @Operation(summary = "删除凭据", description = "只删本人的；已引用它的工作流节点运行时会 fail-loud 提示未配置")
    @Permission("credential:delete")
    @DeleteMapping("/{id}")
    public ResultJson<CredentialIdVo> delete(@PathVariable("id") String id) {
        return webService.delete(id);
    }
}
