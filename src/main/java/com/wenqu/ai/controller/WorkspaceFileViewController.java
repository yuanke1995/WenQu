package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.service.workspacefileapi.WorkspaceFileViewWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 工作区文件的预览地址（浏览器顶层导航用，没有登录态）。
 * <p>本类只做 HTTP 路由；签名校验、错误页与响应头组装在 service.projectfileapi.WorkspaceFileViewWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/project-files")
@RequiredArgsConstructor
@Tag(name = "工作区文件预览", description = "签名地址：把工作区目录里的一个文件开成浏览器标签页")
public class WorkspaceFileViewController {

    private final WorkspaceFileViewWebService webService;

    @Operation(summary = "按签名 token 打开工作区文件",
            description = "地址必须带 ?expire=&sig=（由 /api/ai/project/{id}/files 随列表签发，默认 1 小时有效）。"
                    + "文本按 text/plain、图片按原类型、html 按 text/html 内联返回；签名无效或过期 401")
    @GetMapping("/{token}")
    public ResponseEntity<byte[]> view(@PathVariable("token") String token,
                                       HttpServletRequest request,
                                       @RequestParam(value = "expire", required = false) String expireStr,
                                       @RequestParam(value = "sig", required = false) String sig) {
        return webService.view(token, request, expireStr, sig);
    }
}
