package com.wenqu.ai.service.document;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.service.DocumentFileStore;
import com.wenqu.ai.service.DocumentService;
import com.wenqu.ai.vo.document.DocumentHealthVo;
import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.DocumentVersionVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 文档只读查询：列表可见性过滤、回收站可见过滤、源文件下载响应构造、版本列表。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class DocumentQueryService {

    private final DocumentAccessGuard guard;
    private final DocumentService documentService;

    /** 文档列表：仅返回当前身份可见知识库内的文档（内置库只对管理员可见）。 */
    public List<AiDocument> list(String kbId) {
        List<AiDocument> docs = documentService.list(kbId);
        if (kbId != null && !kbId.isBlank() && !guard.canReadKb(kbId)) {
            return List.of();
        }
        var visibleKbIds = guard.visibleKbManagementIds();
        return docs.stream()
                // kb_id 为空=默认库语义（与检索侧一致）；连默认库都不存在时保守过滤掉
                .filter(d -> {
                    String kid = d.getKbId() == null ? guard.defaultKbId() : d.getKbId();
                    return kid != null && visibleKbIds.contains(kid);
                })
                .toList();
    }

    /** 回收站列表：管理员全量，普通用户仅可管理行。 */
    public List<AiDocument> recycle(String kbId) {
        return documentService.recycleList(kbId).stream()
                .filter(d -> guard.isAdmin() || guard.canManageCreatedBy(d.getCreatedBy()))
                .toList();
    }

    /** 源文件下载：共享范围内才可取，文件名按 RFC 5987 编码。 */
    public ResponseEntity<Resource> downloadSource(String id) {
        guard.requireDocRead(documentService.getDoc(id));
        DocumentFileStore.SourceFile sf = documentService.sourceFileForDownload(id);
        // 文件名 URL 编码（RFC 5987）：中文名在 Content-Disposition 里必须编码，否则部分客户端乱码
        String encoded = URLEncoder.encode(sf.fileName(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new FileSystemResource(sf.path()));
    }

    /** 解析队列状态（排队/执行/终态）。 */
    public ResultJson<ParseQueueStatsVo> queueStats(String kbId) {
        return ResultJson.ok(documentService.queueStats(kbId), "解析队列状态");
    }

    /** 作废（终态失败）解析任务清单。 */
    public ResultJson<List<ParseDeadTaskVo>> deadTasks(String kbId) {
        return ResultJson.ok(documentService.deadTasks(kbId), "作废任务清单");
    }

    /** 文档版本列表（共享范围内可见）。 */
    public ResultJson<List<DocumentVersionVo>> versions(String id) {
        guard.requireDocRead(documentService.getDoc(id));
        return ResultJson.ok(documentService.listVersions(id));
    }
}
