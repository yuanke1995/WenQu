package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SandboxDeliverFileRequest;
import com.wenqu.ai.dto.SandboxRunRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.sandbox.SandboxDeliverService;
import com.wenqu.ai.service.sandbox.SandboxQueryService;
import com.wenqu.ai.vo.project.WorkspaceSessionFilesVo;
import com.wenqu.ai.vo.sandbox.SandboxDeliverResultVo;
import com.wenqu.ai.vo.sandbox.SandboxRunResultVo;
import com.wenqu.ai.vo.sandbox.SandboxStateVo;
import com.wenqu.ai.vo.sandbox.SandboxTreeVo;
import com.wenqu.ai.service.sandbox.SandboxRunService;
import com.wenqu.ai.service.sandbox.SandboxTransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 沙盒目录浏览 + 回答内代码执行（右栏「沙盒」卡 / 代码块「在沙盒中运行」）。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；浏览/下载/取回产物/运行编排在 service.sandbox 下服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/sandbox")
@RequiredArgsConstructor
@Tag(name = "沙盒", description = "会话沙盒目录浏览（state/tree/download，只读不创建容器）与代码块沙盒执行（run）")
public class SandboxController {

    private final SandboxQueryService queryService;
    private final SandboxTransferService transferService;
    private final SandboxDeliverService deliverService;
    private final SandboxRunService runService;

    @Operation(summary = "沙盒状态", description = "当前会话沙盒是否在运行（只探测不创建）+ 用户数据虚拟根路径")
    @Permission("sandbox:read")
    @GetMapping("/state")
    public ResultJson<SandboxStateVo> state(@RequestParam("sessionId") String sessionId) {
        return queryService.state(sessionId);
    }

    @Operation(summary = "列目录", description = "列出沙盒内某目录条目（path/isDir/size）；path 缺省为用户数据根")
    @Permission("sandbox:read")
    @GetMapping("/tree")
    public ResultJson<SandboxTreeVo> tree(@RequestParam("sessionId") String sessionId,
                           @RequestParam(value = "path", required = false) String path) {
        return queryService.tree(sessionId, path);
    }

    @Operation(summary = "下载文件", description = "下载沙盒内指定文件（字节流；目录/不存在返回错误）")
    @Permission("sandbox:read")
    @GetMapping("/download")
    public Object download(@RequestParam("sessionId") String sessionId, @RequestParam("path") String path,
                           HttpServletResponse response) {
        return transferService.download(sessionId, path, response);
    }

    @Operation(summary = "会话沙盒文件清单", description = "列出本会话沙盒目录里的文件（递归、按修改时间倒序，"
            + "隐藏项与依赖目录不列）；读宿主目录，容器回收后照样取得到。可预览的条目另带签名 viewUrl")
    @Permission("sandbox:read")
    @GetMapping("/files")
    public ResultJson<WorkspaceSessionFilesVo> files(@RequestParam("sessionId") String sessionId) {
        return queryService.files(sessionId);
    }

    @Operation(summary = "下载会话沙盒文件", description = "按会话目录内的相对路径取一个文件（字节流）；"
            + "越界、隐藏项、不存在按错误回")
    @Permission("sandbox:read")
    @GetMapping("/files/download")
    public Object downloadFile(@RequestParam("sessionId") String sessionId, @RequestParam("path") String path,
                               HttpServletResponse response) {
        return transferService.downloadFile(sessionId, path, response);
    }

    @Operation(summary = "沙盒文件取回为产物", description = "把本会话沙盒目录里的一个文件登记进「我的产物」"
            + "（与模型交付同一条落库路：写盘 + 登记 + 实时下发产物卡片）。"
            + "受产物侧既有约束：扩展名白名单、单文件 1MB 上限")
    @Permission("sandbox:run")
    @PostMapping("/files/artifact")
    public ResultJson<SandboxDeliverResultVo> deliverFile(@RequestBody SandboxDeliverFileRequest body) {
        return deliverService.deliverFile(body);
    }

    @Operation(summary = "运行代码", description = "在当前会话沙盒里执行一段代码（python/node/bash），返回输出与退出码")
    @Permission("sandbox:run")
    @PostMapping("/run")
    public ResultJson<SandboxRunResultVo> run(@RequestBody(required = false) SandboxRunRequest body) {
        return runService.run(body);
    }
}
