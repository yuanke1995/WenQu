package com.wenqu.ai.service.workflow;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.common.BatchFailureVo;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.workflow.WorkflowValidateVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 工作流的增删改与批量操作（从 {@link WorkflowService} 抽出）。
 *
 * <p>三条口径：
 * <ul>
 *   <li><b>不接受坏图落库</b>：创建/更新都先过结构校验再编译 dry-run——存进去的坏 DSL 要等运行时才炸，
 *       而运行时已经消耗了模型调用；</li>
 *   <li><b>工作区归属 fail-loud</b>：挂不存在的、别人的、已归档的工作区一律拒绝，不静默置空；</li>
 *   <li><b>批量是部分成功的语义</b>：逐条执行、失败条目带原因汇报（{@link BatchResults}），不静默吞。</li>
 * </ul>
 *
 * <p>拆出来的理由：这是「定义面」的写操作，与运行编排/触发/发布无关。
 */
@Slf4j
final class WorkflowCatalogService {

    /** 宿主出口：校验/编译/取行与工作区判权。 */
    interface Host {
        WorkflowMapper workflowMapper();

        WorkflowValidator validator();

        /** 取一条并要求管理权（不存在/无权按 404）。 */
        Workflow requireManage(String id);

        WorkflowDsl parseDsl(String dslText);

        /** 编译 dry-run：结构合法但编不出来时抛错。 */
        void assertCompilable(WorkflowDsl dsl);

        /** 工作区归属校验：空 → null；非空必须是本人的且未归档。 */
        String resolveWorkspaceId(String workspaceId);

        /** 单条发布（批量发布逐条复用）。 */
        void publish(String id, String note);

        /** 单条下线（批量下线逐条复用）。 */
        void unpublish(String id);
    }

    private final WorkspaceService projectService;

    WorkflowCatalogService(WorkspaceService projectService) {
        this.projectService = projectService;
    }

    /** 新建：名称必填、DSL 必须通过结构校验（不接受存进去的坏图） */
    Workflow create(Host host, String name, String description, String dslText, String workspaceId) {
        if (name == null || name.isBlank()){ throw new BizException("请填写工作流名称"); }
        if (name.length() > 100){ throw new BizException("工作流名称不超过 100 个字符"); }
        if (description != null && description.length() > 500){ throw new BizException("描述不超过 500 个字符"); }
        assertValid(host, dslText);
        Workflow row = new Workflow();
        row.setId(UUID.randomUUID().toString());
        row.setUid(RequestUser.uid());
        row.setName(name.trim());
        row.setDescription(description == null ? "" : description.trim());
        row.setDsl(dslText.trim());
        row.setWorkspaceId(host.resolveWorkspaceId(workspaceId));
        row.setStatus("draft");
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        host.workflowMapper().insert(row);
        log.info("[WORKFLOW] 新建工作流 {}（{}） uid={}", row.getName(), row.getId(), row.getUid());
        return row;
    }

    /** 更新工作流的参数包：只改传了的字段。 */
    record UpdateCmd(String name, String description, String dslText, String workspaceId) {
    }

    /** 更新：只改传了的字段；dsl 有变更时重新校验 */
    Workflow update(Host host, String id, UpdateCmd cmd) {
        String name = cmd.name();
        String description = cmd.description();
        String dslText = cmd.dslText();
        String workspaceId = cmd.workspaceId();
        Workflow row = host.requireManage(id);
        if (workspaceId != null){ row.setWorkspaceId(host.resolveWorkspaceId(workspaceId)); }
        if (name != null) {
            if (name.isBlank()){ throw new BizException("工作流名称不能为空"); }
            if (name.length() > 100){ throw new BizException("工作流名称不超过 100 个字符"); }
            row.setName(name.trim());
        }
        if (description != null) {
            if (description.length() > 500){ throw new BizException("描述不超过 500 个字符"); }
            row.setDescription(description.trim());
        }
        if (dslText != null) {
            assertValid(host, dslText);
            row.setDsl(dslText.trim());
        }
        row.setUpdateTime(LocalDateTime.now());
        host.workflowMapper().updateById(row);
        return row;
    }

    /** 删除（本人的）：连带运行记录保留（审计与回放价值独立于定义存在） */
    void delete(Host host, String id) {
        Workflow row = host.requireManage(id);
        host.workflowMapper().deleteById(row.getId());
    }

    /** 批量删除（仅本人创建的可删）：返回 {succeeded:[id], failed:[{id,name,error}]} */
    BatchResultVo batchDelete(Host host, List<String> ids) {
        List<Workflow> rows = loadOwnRows(host, ids);
        List<String> succeeded = new ArrayList<>();
        List<BatchFailureVo> failed = new ArrayList<>();
        for (Workflow row : rows) {
            try {
                host.workflowMapper().deleteById(row.getId());
                log.info("[WORKFLOW] 批量删除工作流 {}（{}）uid={}", row.getName(), row.getId(), row.getUid());
                succeeded.add(row.getId());
            } catch (Exception e) {
                failed.add(BatchResults.failItemVo(row.getId(), row.getName(), BatchResults.errMsg(e)));
            }
        }
        return BatchResults.resultVo(ids, succeeded, failed);
    }

    /** 批量发布：逐条复用单条发布语义（草稿校验 → 版本冻结）；校验不过的条目进 failed 带原因 */
    BatchResultVo batchPublish(Host host, List<String> ids, String note) {
        return batch(host, ids, row -> host.publish(row.getId(), note));
    }

    /** 批量下线：逐条已发布 → 草稿；非已发布条目进 failed 带原因（不静默跳过） */
    BatchResultVo batchUnpublish(Host host, List<String> ids) {
        return batch(host, ids, row -> host.unpublish(row.getId()));
    }

    /** 批量骨架：逐条执行，BizException 带原因进 failed，其余异常同样收进 failed。 */
    private static BatchResultVo batch(Host host, List<String> ids,
                                       java.util.function.Consumer<Workflow> action) {
        List<Workflow> rows = loadOwnRows(host, ids);
        List<String> succeeded = new ArrayList<>();
        List<BatchFailureVo> failed = new ArrayList<>();
        for (Workflow row : rows) {
            try {
                action.accept(row);
                succeeded.add(row.getId());
            } catch (BizException e) {
                failed.add(BatchResults.failItemVo(row.getId(), row.getName(), e.getMessage()));
            }
        }
        return BatchResults.resultVo(ids, succeeded, failed);
    }

    /** 批量口径只碰本人创建的工作流；空选 = 参数错误 */
    private static List<Workflow> loadOwnRows(Host host, List<String> ids) {
        if (ids == null || ids.isEmpty()){ throw new BizException("请先选择要操作的工作流"); }
        List<Workflow> rows = host.workflowMapper().selectList(new LambdaQueryWrapper<Workflow>()
                .in(Workflow::getId, ids)
                .eq(Workflow::getUid, RequestUser.uid()));
        if (rows.isEmpty()){ throw new BizException("所选工作流不存在或无权操作"); }
        return rows;
    }

    /**
     * 校验 + 编译 dry-run（保存前/画布实时校验共用）：
     * 返回 errors（结构问题，逐条可定位）、compiled（翻译层是否吃下）、compileError（未开放类型/库层拒绝原文）。
     */
    WorkflowValidateVo validate(Host host, String dslText) {
        WorkflowDsl dsl;
        try {
            dsl = host.parseDsl(dslText);
        } catch (BizException e) {
            return new WorkflowValidateVo(List.of(e.getMessage()), false, null, null, null);
        }
        List<String> errors = host.validator().validate(dsl);
        int nodeCount = dsl.getNodes() == null ? 0 : dsl.getNodes().size();
        int edgeCount = dsl.getEdges() == null ? 0 : dsl.getEdges().size();
        if (!errors.isEmpty()) {
            return new WorkflowValidateVo(errors, false, nodeCount, edgeCount, null);
        }
        try {
            host.assertCompilable(dsl);
            return new WorkflowValidateVo(errors, true, nodeCount, edgeCount, null);
        } catch (BizException e) {
            return new WorkflowValidateVo(errors, false, nodeCount, edgeCount, e.getMessage());
        }
    }

    /** 结构校验 + 编译 dry-run，两步都过才允许落库。 */
    private static void assertValid(Host host, String dslText) {
        WorkflowDsl dsl = host.parseDsl(dslText);
        List<String> errors = host.validator().validate(dsl);
        if (!errors.isEmpty()){ throw new BizException("工作流校验未通过：" + String.join("；", errors)); }
        host.assertCompilable(dsl);
    }

    /** 归档=收工：已归档工作区不许再挂新工作流（恢复后再绑）。 */
    static void assertWorkspaceNotArchived(Workspace p) {
        if (p != null && Workspace.STATUS_ARCHIVED.equals(p.getStatus())) {
            throw new BizException("工作区已归档：恢复后才能把工作流挂到它上面");
        }
    }

    WorkspaceService projectService() {
        return projectService;
    }
}
