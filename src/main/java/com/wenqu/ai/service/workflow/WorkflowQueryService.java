package com.wenqu.ai.service.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.workflow.WorkflowListVo;
import com.wenqu.ai.vo.workflow.WorkflowVo;

/**
 * 工作流的可见性判定与列表/详情读取（从 {@link WorkflowService} 抽出）。
 *
 * <p>归属口径：<b>谁建归谁</b>——列表恒为本人创建的；共享只读者能加载画布但不能改。
 * 「不存在」与「无权」一律按 404 处理，不泄露存在性（枚举 id 探不出别人有没有这条）。
 *
 * <p>回调签名密钥<b>永不出服务端</b>：详情只回「是否已设置」，明文只在自动化配置里凭管理权取一次。
 *
 * <p>拆出来的理由：这是读路径的判权与派生字段拼装，与写/运行/发布无关；混在一起时改一条可见性
 * 规则要在执行代码里翻找，而漏一处就是越权读。
 */
final class WorkflowQueryService {

    /** 宿主出口：可见性判定（部门/角色共享规则在 ResourceVisibilityService）。 */
    interface Host {
        WorkflowMapper workflowMapper();

        WorkflowRunMapper runMapper();

        ResourceVisibilityService visibility();

        /** 身份 → 可见性判权主体。 */
        ResourceVisibilityService.Principal principal(WorkflowService.Principal p);
    }

    /** 可见的工作流列表：谁建归谁，恒为本人创建的（mine） */
    WorkflowListVo listVisible(Host host, WorkflowService.Principal p) {
        List<Workflow> mine = host.workflowMapper().selectList(new LambdaQueryWrapper<Workflow>()
                .eq(Workflow::getUid, p.uid())
                .orderByDesc(Workflow::getUpdateTime));
        fillLastRun(host, mine);
        for (Workflow w : mine){ decorate(host, w, p, true); }
        return new WorkflowListVo(mine.stream().map(WorkflowVo::from).toList());
    }

    /** 批量回填最近一次运行状态与时刻（列表页展示；派生信息不落库） */
    private static void fillLastRun(Host host, List<Workflow> rows) {
        if (rows.isEmpty()){ return; }
        List<String> ids = rows.stream().map(Workflow::getId).toList();
        List<WorkflowRun> recent = host.runMapper().selectList(new LambdaQueryWrapper<WorkflowRun>()
                .in(WorkflowRun::getWorkflowId, ids)
                .orderByDesc(WorkflowRun::getStartedAt)
                .last("LIMIT 500"));
        Map<String, WorkflowRun> last = new LinkedHashMap<>();
        for (WorkflowRun r : recent){ last.putIfAbsent(r.getWorkflowId(), r); }// 已按时间倒序，首条即最近// 已按时间倒序，首条即最近
        for (Workflow w : rows) {
            WorkflowRun r = last.get(w.getId());
            if (r != null) {
                w.setLastRunStatus(r.getStatus());
                w.setLastRunAt(r.getStartedAt());
                w.setLastRunId(r.getId());
            }
        }
    }

    /** 详情（共享只读者也能加载画布）：附 myPermission/mine，回调密钥本体不外泄 */
    Workflow getVisible(Host host, String id) {
        WorkflowService.Principal p = WorkflowService.Principal.current();
        Workflow row = loadVisible(host, id, p);
        decorate(host, row, p, p.uid() != null && p.uid().equals(row.getUid()));
        return row;
    }

    /** 派生字段填充 + 敏感字段脱敏（回调签名密钥只回"是否已设置"，不回明文） */
    private static void decorate(Host host, Workflow w, WorkflowService.Principal p, boolean mine) {
        w.setMine(mine);
        w.setMyPermission(host.visibility().canManage(host.principal(p), w.getUid()) ? "MANAGE" : "READ");
        w.setCallbackSecretSet(w.getCallbackSecret() != null && !w.getCallbackSecret().isBlank());
        w.setCallbackSecret(null);
    }

    /** 取一条工作流并要求管理权（创建者）；不存在与无权都按 404（不泄露存在性） */
    Workflow requireManage(Host host, String id) {
        WorkflowService.Principal p = WorkflowService.Principal.current();
        Workflow row = host.workflowMapper().selectById(id);
        if (row == null){ throw new BizException(404, "工作流不存在"); }
        if (!host.visibility().canManage(host.principal(p), row.getUid())) {
            throw new BizException(404, "工作流不存在");
        }
        return row;
    }

    /** 取一条工作流并要求读取权（创建者 / 共享读取 / 共享管理）；不存在与无权都按 404 */
    Workflow requireRead(Host host, String id) {
        return loadVisible(host, id, WorkflowService.Principal.current());
    }

    /** 读取权校验后取行（共享只读者可见）。 */
    Workflow loadVisible(Host host, String workflowId, WorkflowService.Principal p) {
        Workflow row = host.workflowMapper().selectById(workflowId);
        if (row == null){ throw new BizException(404, "工作流不存在"); }
        // canRead 自含「创建者=管理」一档，不必再叠 canManage
        if (!host.visibility().canRead(host.principal(p), row.getUid())) {
            throw new BizException(404, "工作流不存在");
        }
        return row;
    }

    /** 归属本人可管的工作流（不存在 / 无管理权返回 null）——市场上架附带绑定工作流用，不 fail-loud */
    Workflow getOwnOrNull(Host host, String id) {
        if (id == null || id.isBlank()){ return null; }
        try {
            return requireManage(host, id);
        } catch (BizException e) {
            return null;
        }
    }

    /** 当前登录用户（触发/创建时的归属人）。 */
    static String currentUid() {
        return RequestUser.uid();
    }
}
