package com.wenqu.ai.service.workflow;

import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.util.RequestUser;

/**
 * 工作流与工作区归属的校验（从 {@link WorkflowService} 抽出）：
 * 创建/更新时的归属解析、运行前的归档拦截、事件触发的归档拦截。
 */
@Component
final class WorkflowWorkspaceGuard {

    private final WorkspaceService projectService;

    WorkflowWorkspaceGuard(WorkspaceService projectService) {
        this.projectService = projectService;
    }

    /** 工作区归属校验：空 -> null（不挂工作区）；非空必须是本人的工作区（fail-loud）。 */
    String resolveWorkspaceId(String workspaceId) {
        if (workspaceId == null){ return null; }
        String pid = workspaceId.trim();
        if (pid.isEmpty()){ return null; }
        Workspace p = projectService.ownedOrNull(RequestUser.uid(), pid);
        if (p == null) {
            throw new BizException("工作区不存在或不属于你：" + pid);
        }
        // 归档=收工：不给已归档的工作区挂新工作流（恢复后再绑）
        if (Workspace.STATUS_ARCHIVED.equals(p.getStatus())) {
            throw new BizException("工作区已归档：恢复后才能把工作流挂到它上面");
        }
        return pid;
    }

    /**
     * 归档=收工：归属的工作区已归档则不许运行（fail-loud）。
     * <p>手动/调试触发直接抛错让人知道为什么没跑；定时触发由调用方按「跳过本轮」处理
     * （背景扫描没有人看报错，留一条跳过记录即可）。
     */
    void assertWorkspaceActive(Workflow row) {
        if (row == null || row.getWorkspaceId() == null || row.getWorkspaceId().isBlank()){ return; }
        Workspace p = projectService.byId(row.getWorkspaceId());
        if (p != null && Workspace.STATUS_ARCHIVED.equals(p.getStatus())) {
            String name = p.getName() == null || p.getName().isBlank() ? "未命名工作区" : p.getName();
            throw new BizException("工作区「" + name + "」已归档：恢复后才能运行");
        }
    }

    /** 事件触发派发的守卫（与定时同口径）：归属工作区已归档则拒绝。 */
    void assertWorkspaceArchived(Workflow row, String scene) {
        if (row.getWorkspaceId() == null || row.getWorkspaceId().isBlank()){ return; }
        Workspace proj = projectService.byId(row.getWorkspaceId());
        if (proj != null && Workspace.STATUS_ARCHIVED.equals(proj.getStatus())) {
            throw new BizException("该工作流归属的工作区已归档：" + scene + "被拒绝（恢复工作区后再试）");
        }
    }
}
