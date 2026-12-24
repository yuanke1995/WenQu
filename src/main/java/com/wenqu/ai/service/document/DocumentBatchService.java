package com.wenqu.ai.service.document;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import com.wenqu.ai.dto.DocumentBatchReparseRequest;
import com.wenqu.ai.dto.DocumentBatchStatusRequest;
import com.wenqu.ai.dto.DocumentIdsRequest;
import com.wenqu.ai.vo.document.RecycleBatchItemVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 文档批量操作编排：回收站批量恢复/彻底删除/清空、批量删除、批量重解析、批量启停。
 * 逐条校验管理权，无权限项跳过并在结果明细里说明，不让批量接口成为越权通道。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DocumentBatchService {

    private final DocumentAccessGuard guard;
    private final DocumentService documentService;
    private final AuditService audit;

    public ResultJson<String> purgeRecycle(String kbId) {
        int ok = 0;
        int skipped = 0;
        int failed = 0;
        String firstFailure = null;
        for (var d : documentService.recycleList(kbId)) {
            try {
                guard.requireRecycledManage(d.getId());
            } catch (Exception e) {
                skipped++;
                continue;
            }
            try {
                documentService.purge(d.getId());
                ok++;
            } catch (Exception e) {
                failed++;
                if (firstFailure == null) {
                    firstFailure = e.getMessage() == null ? d.getFileName() : e.getMessage();
                }
                log.warn("[AUDIT] 清空回收站删除失败 docId={} file={}: {}", d.getId(), d.getFileName(), e.getMessage());
            }
        }
        String msg = "已彻底删除 " + ok + " 个"
                + (skipped > 0 ? "，跳过 " + skipped + " 个无权限文档" : "")
                + (failed > 0 ? "，" + failed + " 个删除失败（首条：" + firstFailure + "）" : "");
        return ok == 0 && failed > 0 ? ResultJson.error(msg) : ResultJson.ok(msg, msg);
    }

    public ResultJson<List<RecycleBatchItemVo>> batchRestore(DocumentIdsRequest body) {
        List<RecycleBatchItemVo> results = new ArrayList<>();
        long ok = 0;
        for (String id : idsOf(body)) {
            RecycleBatchItemVo item = recycleBatchItem(id, () -> {
                guard.requireRecycledManage(id);
                documentService.restore(id);
            });
            if (item.success()) {
                ok++;
            }
            results.add(item);
        }
        audit.record("[AUDIT] 回收站批量恢复 operator={} total={} ok={}",
                RequestUser.uid(), results.size(), ok);
        return ResultJson.ok(results, recycleBatchMsg("恢复", results.size(), ok));
    }

    public ResultJson<List<RecycleBatchItemVo>> batchPurge(DocumentIdsRequest body) {
        List<RecycleBatchItemVo> results = new ArrayList<>();
        long ok = 0;
        for (String id : idsOf(body)) {
            RecycleBatchItemVo item = recycleBatchItem(id, () -> {
                guard.requireRecycledManage(id);
                documentService.purge(id);
            });
            if (item.success()) {
                ok++;
            }
            results.add(item);
        }
        audit.record("[AUDIT] 回收站批量彻底删除 operator={} total={} ok={}",
                RequestUser.uid(), results.size(), ok);
        return ResultJson.ok(results, recycleBatchMsg("彻底删除", results.size(), ok));
    }

    public ResultJson<String> batchDelete(DocumentIdsRequest body) {
        List<String> ids = idsOf(body);
        List<String> allowed = new ArrayList<>();
        for (String docId : ids) {
            var doc = documentService.getDoc(docId);
            if (doc != null && guard.canManageCreatedBy(doc.getCreatedBy())) {
                allowed.add(docId);
            } else {
                audit.warn("[AUDIT] 批量删除跳过无权限文档 operator={} docId={}", RequestUser.uid(), docId);
            }
        }
        documentService.batchDelete(allowed);
        audit.record("[AUDIT] 批量删除文档 operator={} count={} ids={}", RequestUser.uid(), allowed.size(), allowed);
        return ResultJson.ok("删除成功（" + allowed.size() + "/" + ids.size() + "，无权限的已跳过）");
    }

    public ResultJson<List<RecycleBatchItemVo>> batchReparse(DocumentBatchReparseRequest body) {
        List<String> ids = body.getIds() == null ? List.of() : body.getIds().stream()
                .map(String::valueOf).toList();
        String kbId = body.getKbId();
        if (kbId != null && !kbId.isBlank()) {
            guard.requireKbManage(kbId);
            Set<String> tableIds = documentService.list(kbId).stream()
                    .filter(d -> {
                        String ft = d.getFileType() == null ? "" : d.getFileType().toLowerCase();
                        return "xlsx".equals(ft) || "csv".equals(ft);
                    })
                    .map(com.wenqu.ai.model.AiDocument::getId)
                    .collect(Collectors.toSet());
            ids = ids.isEmpty() ? List.copyOf(tableIds)
                    : ids.stream().filter(tableIds::contains).toList();
        }
        List<RecycleBatchItemVo> results = new ArrayList<>();
        for (String id : ids) {
            results.add(reparseItem(id));
        }
        long ok = results.stream().filter(RecycleBatchItemVo::success).count();
        audit.record("[AUDIT] 批量重解析 operator={} total={} ok={}", RequestUser.uid(), ids.size(), ok);
        return ResultJson.ok(results, "已提交 " + ok + "/" + ids.size() + " 个重解析");
    }

    public ResultJson<String> batchStatus(DocumentBatchStatusRequest body) {
        List<String> ids = body.getIds() == null ? List.of() : body.getIds().stream()
                .map(String::valueOf).toList();
        int status = body.getStatus() == null ? 0 : body.getStatus();
        List<String> allowed = new ArrayList<>();
        for (String docId : ids) {
            var doc = documentService.getDoc(docId);
            if (doc != null && guard.canManageCreatedBy(doc.getCreatedBy())) {
                allowed.add(docId);
            }
        }
        documentService.batchUpdateStatus(allowed, status);
        return ResultJson.ok("操作成功（" + allowed.size() + "/" + ids.size() + "，无权限的已跳过）");
    }

    private RecycleBatchItemVo reparseItem(String id) {
        try {
            var doc = documentService.getDoc(id);
            guard.requireDocManage(doc);
            documentService.reparse(id);
            return new RecycleBatchItemVo(id, doc == null ? null : doc.getFileName(), true, "已提交解析");
        } catch (Exception e) {
            return new RecycleBatchItemVo(id, null, false, e.getMessage());
        }
    }

    private List<String> idsOf(DocumentIdsRequest body) {
        return body == null || body.getIds() == null ? List.of() : body.getIds();
    }

    private RecycleBatchItemVo recycleBatchItem(String id, Runnable action) {
        try {
            action.run();
            return new RecycleBatchItemVo(id, null, true, null);
        } catch (Exception e) {
            return new RecycleBatchItemVo(id, null, false, e.getMessage());
        }
    }

    private String recycleBatchMsg(String verb, int total, long ok) {
        return "已" + verb + " " + ok + "/" + total + " 个" + (ok < total ? "，失败项见明细" : "");
    }
}
