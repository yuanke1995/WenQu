package com.wenqu.ai.service.attachmentapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ChatUploadService;
import com.wenqu.ai.service.RateLimitService;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/** 聊天附件上传限流与有效性批量校验。 */
@Service
@RequiredArgsConstructor
public class ChatAttachmentWebService {

    private final RateLimitService rateLimitService;
    private final ChatUploadService chatUploadService;

    public ResultJson uploadAttachment(MultipartFile file, HttpServletRequest httpRequest) {
        String userId = RequestUser.uid();
        rateLimitService.checkRateLimit("upload", RequestUser.SYSTEM.equals(userId)
                ? "ip:" + ClientIp.of(httpRequest) : "user:" + userId);
        return ResultJson.ok(chatUploadService.save(file, userId), "上传完成");
    }

    public ResultJson liveAttachments(List<String> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) return ResultJson.ok(Map.of("live", List.of()));
        if (fileIds.size() > 50) throw new BizException("一次最多校验 50 个附件");
        return ResultJson.ok(Map.of("live", chatUploadService.liveIds(fileIds, RequestUser.uid())));
    }
}
