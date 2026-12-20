package com.wenqu.ai.service.document;

import com.wenqu.ai.dto.DocumentRollbackRequest;
import com.wenqu.ai.dto.DocumentStatusRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.AuditService;
import com.wenqu.ai.service.DocumentService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 单文档生命周期操作编排：删除/恢复/彻底删除/启停/重解析/刷新配置/图片描述补齐/标签/版本回滚与任务清理。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class DocumentCommandService {

    private final DocumentAccessGuard guard;
    private final DocumentService documentService;
    private final AuditService audit;

    public ResultJson<String> delete(String id) {
        guard.requireDocManage(documentService.getDoc(id));
        documentService.delete(id);
        audit.record("[AUDIT] 删除文档 operator={} docId={}", RequestUser.uid(), id);
        return ResultJson.ok("已移入回收站");
    }

    public ResultJson<String> restore(String id) {
        guard.requireRecycledManage(id);
        documentService.restore(id);
        return ResultJson.ok("已恢复");
    }

    public ResultJson<String> purgeDoc(String id) {
        guard.requireRecycledManage(id);
        documentService.purge(id);
        return ResultJson.ok("已彻底删除");
    }

    public ResultJson<String> updateStatus(String id, DocumentStatusRequest body) {
        guard.requireDocManage(documentService.getDoc(id));
        documentService.updateStatus(id, body.getStatus());
        return ResultJson.ok("操作成功");
    }

    public ResultJson<String> reparse(String id) {
        guard.requireDocManage(documentService.getDoc(id));
        documentService.reparse(id);
        return ResultJson.ok("已重新提交解析");
    }

    public ResultJson<String> refreshConfig(String id, int autoRefresh, String refreshCron) {
        guard.requireDocManage(documentService.getDoc(id));
        documentService.setRefreshConfig(id, autoRefresh, refreshCron);
        return ResultJson.ok("已更新自动刷新配置");
    }

    public ResultJson<String> backfillDescriptions(String id) {
        guard.requireDocManage(documentService.getDoc(id));
        documentService.backfillImageDescriptions(id);
        return ResultJson.ok("已提交图片描述补齐任务");
    }

    public ResultJson<String> setTags(String id, String tags) {
        guard.requireDocManage(documentService.getDoc(id));
        documentService.setTags(id, tags);
        return ResultJson.ok("已更新标签");
    }

    public ResultJson<String> rollback(String id, DocumentRollbackRequest body) {
        guard.requireDocManage(documentService.getDoc(id));
        documentService.rollback(id, body.getVersion());
        audit.record("[AUDIT] 回滚文档版本 operator={} docId={} version={}",
                RequestUser.uid(), id, body.getVersion());
        return ResultJson.ok("回滚成功");
    }

    /** 删除一条解析任务：文档还在则校验管理权；已删孤儿任务仅凭权限点清理。 */
    public ResultJson<Integer> deleteTask(String taskId) {
        var doc = documentService.getDocByTask(taskId);
        if (doc != null) {
            guard.requireDocManage(doc);
        }
        int n = documentService.deleteParseTask(taskId);
        return ResultJson.ok(n, n > 0 ? "已删除任务" : "任务不存在");
    }
}
