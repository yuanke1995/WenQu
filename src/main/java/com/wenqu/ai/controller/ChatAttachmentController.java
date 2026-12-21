package com.wenqu.ai.controller;

import com.wenqu.ai.vo.chat.ChatLiveAttachmentsVo;
import com.wenqu.ai.vo.chat.ChatUploadedVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.attachmentapi.ChatAttachmentWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 聊天附件（上传 / 有效性校验）。
 * <p>本类只做 HTTP 路由；限流与附件存取校验在 service.attachmentapi.ChatAttachmentWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "聊天附件", description = "聊天附件上传与有效性校验")
public class ChatAttachmentController {

    private final ChatAttachmentWebService webService;

    @Operation(summary = "上传聊天附件", description = "把聊天附件先上传换 fileId（问答请求体只带 fileId，不再内联 base64）；"
            + "文件按用户隔离落盘、超期自动清理；按用户限频（ratelimit.uploadPerMinute）")
    @ApiResponse(responseCode = "200", description = "返回 {fileId,name,mime,size}")
    @Permission("chat:use")
    @PostMapping("/chat/attachment")
    public ResultJson<ChatUploadedVo> uploadAttachment(
            @Parameter(description = "附件文件")
            @RequestParam("file") MultipartFile file,
            HttpServletRequest httpRequest) {
        return webService.uploadAttachment(file, httpRequest);
    }

    @Operation(summary = "批量校验聊天附件是否仍可重发",
            description = "入参为 fileId 的 JSON 数组，返回其中仍可读回的子集 live；"
                    + "只查当前用户自己的上传目录，形态非法或不属于本人的 id 一律按不在处理。一次最多 50 个")
    @ApiResponse(responseCode = "200", description = "返回 {live:[fileId]}")
    @Permission("chat:use")
    @PostMapping("/chat/attachment/live")
    public ResultJson<ChatLiveAttachmentsVo> liveAttachments(
            @Parameter(description = "待校验的 fileId 数组")
            @RequestBody List<String> fileIds) {
        return webService.liveAttachments(fileIds);
    }
}
