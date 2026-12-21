package com.wenqu.ai.service.workflow;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.model.Workflow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.model.ModelReferenceScanner;

/**
 * 工作流节点里的模型引用扫描（草稿 DSL 与已发布 DSL 命中任一就算一条）。
 */
@Component
@RequiredArgsConstructor
public class WorkflowReferenceFinder {

    /** 单类引用返回条数上限（防止一个供应商被几百个库引用时把响应撑爆；超出只给计数） */
    private static final int PER_KIND_MAX = 50;

    private final WorkflowMapper workflowMapper;

    /**
     * 工作流节点里的模型（草稿 DSL 与已发布 DSL 命中任一就算这一条）。
     * DSL 是整段 JSON，节点模型没有独立列，只能整列粗筛；具体哪个节点要进编辑器才看得到，
     * 所以这里按工作流给一条，而不是按节点给一堆。
     */
    public List<ModelReferenceScanner.Reference> references(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        String needle = "\"" + prefix;
        for (Workflow w : workflowMapper.selectList(new QueryWrapper<Workflow>()
                .and(q -> q.like("dsl", needle).or().like("published_dsl", needle)))) {
            if (out.size() >= PER_KIND_MAX){ break; }
            out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_WORKFLOW,
                    "工作流节点", w.getName(), w.getId(),
                    "该工作流有节点用它，运行会失败（草稿与已发布版本都算）", true));
        }
        return out;
    }
}
