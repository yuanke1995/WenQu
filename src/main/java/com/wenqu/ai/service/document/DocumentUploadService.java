package com.wenqu.ai.service.document;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.common.DuplicateUploadException;
import com.wenqu.ai.dto.DocumentUploadRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.AuditService;
import com.wenqu.ai.service.DocumentService;
import com.wenqu.ai.vo.document.DocumentRowVo;
import com.wenqu.ai.vo.document.RecycleBatchItemVo;
import com.wenqu.ai.service.RateLimitService;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;

/**
 * 文档上传入口编排：限流、大小/描述/目标库校验、单/批上传与网页导入、审计记录。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class DocumentUploadService {

    private final RateLimitService rateLimitService;
    private final DocumentAccessGuard guard;
    private final DocumentService documentService;
    private final AuditService audit;

    /** 单文档上传：异步解析，返回文档 ID 与解析状态。 */
    public ResultJson<DocumentRowVo> upload(MultipartFile file, DocumentUploadRequest req,
        HttpServletRequest httpRequest)
            throws Exception {
        rateLimitService.checkRateLimit("upload", guard.rateIdentity(httpRequest));
        guard.checkUploadSize(file);
        checkDescription(req.getDescription());
        guard.requireKbManage(req.getKbId());
        var doc = documentService.upload(file, req.getDescription(), req.getKbId(), req.getVisionRef(), req.isForce());
        audit.record("[AUDIT] 上传文档 operator={} docId={} file={} size={}", RequestUser.uid(),
                doc.getId(), file.getOriginalFilename(), file.getSize());
        return ResultJson.ok(DocumentRowVo.from(doc), "已提交解析");
    }

    /** 网页 URL 导入：抓取 HTML 快照入库，异步走与上传相同链路。 */
    public ResultJson<DocumentRowVo> importUrl(String url, DocumentUploadRequest req,
        HttpServletRequest httpRequest) throws Exception {
        rateLimitService.checkRateLimit("upload", guard.rateIdentity(httpRequest));
        if (url == null || url.isBlank()) {
            throw new BizException("URL 不能为空");
        }
        checkDescription(req.getDescription());
        guard.requireKbManage(req.getKbId());
        var doc = documentService.importFromUrl(url, req.getDescription(), req.getKbId());
        audit.record("[AUDIT] 网页导入 operator={} docId={} url={}", RequestUser.uid(), doc.getId(), url);
        return ResultJson.ok(DocumentRowVo.from(doc), "已提交解析");
    }

    /** 批量上传：逐个提交异步解析，单文件失败以明细回报，不中断其他文件。 */
    public ResultJson<List<RecycleBatchItemVo>> uploadBatch(MultipartFile[] files, DocumentUploadRequest req,
        HttpServletRequest httpRequest) {
        rateLimitService.checkRateLimit("upload", guard.rateIdentity(httpRequest));
        checkDescription(req.getDescription());
        guard.requireKbManage(req.getKbId());
        List<RecycleBatchItemVo> results = new ArrayList<>();
        String description = (req.getDescription() == null || req.getDescription().isBlank())
                ? null : req.getDescription();
        for (MultipartFile file : files) {
            results.add(uploadOne(file, description, req));
        }
        audit.record("[AUDIT] 批量上传 operator={} count={}", RequestUser.uid(), files.length);
        return ResultJson.ok(results);
    }

    private RecycleBatchItemVo uploadOne(MultipartFile file, String description, DocumentUploadRequest req) {
        String fileName = file.getOriginalFilename();
        try {
            guard.checkUploadSize(file);
            var doc = documentService.upload(file, description, req.getKbId(), req.getVisionRef(), req.isForce());
            return new RecycleBatchItemVo(doc.getId(), fileName, true, "已提交解析");
        } catch (DuplicateUploadException e) {
            return new RecycleBatchItemVo(null, fileName, false, e.getMessage());
        } catch (Exception e) {
            return new RecycleBatchItemVo(null, fileName, false, e.getMessage());
        }
    }

    private void checkDescription(String description) {
        if (description != null && description.length() > 500) {
            throw new BizException("文档描述过长（最多 500 字）");
        }
    }
}
