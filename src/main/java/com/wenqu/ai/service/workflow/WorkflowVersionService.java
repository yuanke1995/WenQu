package com.wenqu.ai.service.workflow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowVersionMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowVersion;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.workflow.WorkflowPublishVo;
import com.wenqu.ai.vo.workflow.WorkflowRollbackVo;
import com.wenqu.ai.vo.workflow.WorkflowUnpublishVo;
import com.wenqu.ai.vo.workflow.WorkflowVersionVo;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 工作流发布与版本历史（从 {@link WorkflowService} 抽出）。
 *
 * <p>核心口径：<b>发布 = 冻结一份 DSL 快照并递增版本号</b>，之后草稿继续可改而不影响已发布行为；
 * <b>回滚 = 拿历史版本 DSL 再发一版</b>，而不是把指针挪回去——写指针式回滚会让「历史」失去可追溯性
 * （v3 回滚到 v1 后，v2/v3 到底还算不算发布过就说不清了）。
 *
 * <p>发布前的校验是双重的且顺序有意义：结构校验（{@link WorkflowValidator}）先给出人能读的原因，
 * 编译 dry-run 再拦「结构合法但图编不出来」的情况（缺模型、悬空边）。两者都过才落版本行。
 *
 * <p>拆出来的理由：这是一族「版本表 + 工作流行状态机」的写操作，与运行/触发/审批无关；
 * 混在 1800 行的运行编排里时，改发布语义要在执行代码中翻找。
 */
final class WorkflowVersionService {

    /** 宿主出口：工作流行的取用与 DSL 解析/编译校验（都由 WorkflowService 提供，避免复制依赖）。 */
    interface Host {
        WorkflowMapper workflowMapper();

        WorkflowValidator validator();

        /** 取一条并要求管理权（不存在/无权按 404）。 */
        Workflow requireManage(String id);

        /** 取一条并要求读取权。 */
        Workflow requireRead(String id);

        WorkflowDsl parseDsl(String dslText);

        /** 编译 dry-run：结构合法但编不出来（缺模型/悬空边）时抛错。 */
        void assertCompilable(WorkflowDsl dsl);
    }

    private final WorkflowVersionMapper versionMapper;

    WorkflowVersionService(WorkflowVersionMapper versionMapper) {
        this.versionMapper = versionMapper;
    }

    /**
     * 发布当前草稿为新版本：草稿校验通过 → 版本号 +1 → 落版本行 → 工作流切到该版本
     * （{@code status=published}，{@code published_dsl} 锁定）。
     * <p>发布后草稿继续可改，改动画布<b>不影响</b>已发布版本的行为——API 触发与智能体绑定跑的
     * 都是 {@code published_dsl}（对齐 Dify/Coze 的「发布版本」语义）。
     */
    WorkflowPublishVo publish(Host host, String id, String note) {
        Workflow row = host.requireManage(id);
        WorkflowDsl dsl = host.parseDsl(row.getDsl());
        List<String> errors = host.validator().validate(dsl);
        if (!errors.isEmpty()){ throw new BizException("工作流校验未通过，无法发布：" + String.join("；", errors)); }
        host.assertCompilable(dsl);
        int version = nextVersion(row.getId());
        WorkflowVersion v = newVersionRow(row.getId(), version, row.getDsl().trim(),
                note == null || note.isBlank() ? null : note.trim());
        versionMapper.insert(v);
        applyPublished(host, row, v);
        return new WorkflowPublishVo(row.getId(), version, v.getPublishedAt().toString(), row.getStatus());
    }

    /** 下线（回到草稿态）：已发布版本记录保留（历史可查，再发布即新版本） */
    WorkflowUnpublishVo unpublish(Host host, String id) {
        Workflow row = host.requireManage(id);
        if (!"published".equals(row.getStatus())) {
            throw new BizException("该工作流当前不是已发布状态（" + row.getStatus() + "）");
        }
        row.setStatus("draft");
        row.setUpdateTime(LocalDateTime.now());
        host.workflowMapper().updateById(row);
        return new WorkflowUnpublishVo(row.getId(), row.getStatus());
    }

    /** 版本历史（新→旧）：版本号/说明/发布者/时间；DSL 大体量，只在详情接口给。共享只读者可见 */
    List<WorkflowVersionVo> listVersions(Host host, String id) {
        Workflow row = host.requireRead(id);
        List<WorkflowVersion> rows = versionMapper.selectList(new LambdaQueryWrapper<WorkflowVersion>()
                .eq(WorkflowVersion::getWorkflowId, row.getId())
                .orderByDesc(WorkflowVersion::getVersion));
        List<WorkflowVersionVo> out = new ArrayList<>();
        for (WorkflowVersion v : rows) {
            out.add(new WorkflowVersionVo(
                    v.getVersion(),
                    v.getNote(),
                    v.getPublishedBy(),
                    v.getPublishedAt(),
                    v.getVersion() != null && v.getVersion().equals(row.getPublishedVersion())));
        }
        return out;
    }

    /**
     * 回滚到指定版本：取该版本的 DSL <b>再发一版</b>（版本号继续递增）。
     * 不改写历史——回滚动作本身也是一次发布，可再次回滚（写指针式回滚会让历史不可追溯）。
     */
    WorkflowRollbackVo rollback(Host host, String id, int targetVersion) {
        Workflow row = host.requireManage(id);
        WorkflowVersion target = versionMapper.selectOne(new LambdaQueryWrapper<WorkflowVersion>()
                .eq(WorkflowVersion::getWorkflowId, row.getId())
                .eq(WorkflowVersion::getVersion, targetVersion)
                .last("LIMIT 1"));
        if (target == null){ throw new BizException(404, "版本 v" + targetVersion + " 不存在"); }
        WorkflowDsl dsl = host.parseDsl(target.getDsl());
        List<String> errors = host.validator().validate(dsl);
        if (!errors.isEmpty()) {
            throw new BizException("版本 v" + targetVersion + " 的工作流定义已不符合当前校验规则，无法回滚："
                    + String.join("；", errors));
        }
        int version = nextVersion(row.getId());
        WorkflowVersion v = newVersionRow(row.getId(), version, target.getDsl(), "回滚至 v" + targetVersion);
        versionMapper.insert(v);
        applyPublished(host, row, v);
        return new WorkflowRollbackVo(row.getId(), version, targetVersion);
    }

    /** 下一个版本号（当前最大 + 1；无历史从 1 起） */
    private int nextVersion(String workflowId) {
        List<WorkflowVersion> rows = versionMapper.selectList(new LambdaQueryWrapper<WorkflowVersion>()
                .eq(WorkflowVersion::getWorkflowId, workflowId)
                .orderByDesc(WorkflowVersion::getVersion)
                .last("LIMIT 1"));
        return rows.isEmpty() || rows.get(0).getVersion() == null ? 1 : rows.get(0).getVersion() + 1;
    }

    private static WorkflowVersion newVersionRow(String workflowId, int version, String dsl, String note) {
        WorkflowVersion v = new WorkflowVersion();
        v.setId(UUID.randomUUID().toString());
        v.setWorkflowId(workflowId);
        v.setVersion(version);
        v.setDsl(dsl);
        v.setNote(note);
        v.setPublishedBy(RequestUser.uid());
        v.setPublishedAt(LocalDateTime.now());
        return v;
    }

    /** 把工作流行切到刚落的版本（published_dsl 锁死，草稿不动）。 */
    private static void applyPublished(Host host, Workflow row, WorkflowVersion v) {
        row.setStatus("published");
        row.setPublishedDsl(v.getDsl());
        row.setPublishedVersion(v.getVersion());
        row.setPublishedAt(v.getPublishedAt());
        row.setPublishedBy(v.getPublishedBy());
        row.setUpdateTime(LocalDateTime.now());
        host.workflowMapper().updateById(row);
    }
}
