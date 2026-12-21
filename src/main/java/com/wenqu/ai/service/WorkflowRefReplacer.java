package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.vo.provider.ProviderReplaceItemVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工作流 DSL 的模型引用批量替换（草稿 + 已发布两份都换）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class WorkflowRefReplacer {

    private final WorkflowMapper workflowMapper;

    /**
     * 工作流 DSL 里的 modelRef（草稿 + 已发布两份都换——只换草稿的话，下一次发布又把旧值带回来）。
     * DSL 是整段 JSON，节点模型没有独立列；按 {@code "providerId/modelId"} 全串正则替换，
     * 每个不同模型名各算一处。
     */
    void replaceWorkflows(String prefix, Provider target, String uid,
                          List<ProviderReplaceItemVo> replaced, List<ProviderReplaceItemVo> failed,
                          BiFunction<String, Provider, String> mapper) {
        Pattern pat = Pattern.compile("\"" + Pattern.quote(prefix) + "([^\"\\\\]+)\"");
        for (Workflow w : workflowMapper.selectList(new LambdaQueryWrapper<Workflow>().eq(Workflow::getUid, uid))) {
            replaceWorkflow(pat, w, prefix, target, replaced, failed, mapper);
        }
    }

    private void replaceWorkflow(Pattern pat, Workflow w, String prefix, Provider target,
                                 List<ProviderReplaceItemVo> replaced, List<ProviderReplaceItemVo> failed,
                                 BiFunction<String, Provider, String> mapper) {
        String dsl = w.getDsl();
        String pub = w.getPublishedDsl();
        boolean dslHit = dsl != null && dsl.contains("\"" + prefix);
        boolean pubHit = pub != null && pub.contains("\"" + prefix);
        if (!dslHit && !pubHit){ return; }
        List<String> names = distinctRefs(pat, dslHit ? dsl : "", pubHit ? pub : "");
        RewriteState state = new RewriteState(dsl, pub, dslHit, pubHit);
        for (String oldRef : names) {
            applyRef(w, oldRef, target, state, replaced, mapper);
        }
        if (state.any) {
            updateWorkflow(w, state);
        }
        if (state.anyFail) {
            failed.add(new ProviderReplaceItemVo("工作流节点", w.getName(), null,
                    "目标供应商「" + target.getName() + "」未登记同名启用模型，该处保持不变；"
                            + "可在「查看引用」里逐处改选"));
        }
    }

    private static void applyRef(Workflow w, String oldRef, Provider target, RewriteState state,
                                 List<ProviderReplaceItemVo> replaced,
                                 BiFunction<String, Provider, String> mapper) {
        String nr = mapper.apply(oldRef, target);
        if (nr == null) {
            state.anyFail = true;
            return;
        }
        if (state.dslHit){ state.dsl = state.dsl.replace("\"" + oldRef + "\"", "\"" + nr + "\""); }
        if (state.pubHit){ state.pub = state.pub.replace("\"" + oldRef + "\"", "\"" + nr + "\""); }
        state.any = true;
        replaced.add(new ProviderReplaceItemVo("workflow", w.getName() + "·" + modelIdOf(oldRef), nr, null));
    }

    private void updateWorkflow(Workflow w, RewriteState state) {
        LambdaUpdateWrapper<Workflow> upd = new LambdaUpdateWrapper<Workflow>().eq(Workflow::getId, w.getId());
        if (state.dslHit){ upd.set(Workflow::getDsl, state.dsl); }
        if (state.pubHit){ upd.set(Workflow::getPublishedDsl, state.pub); }
        workflowMapper.update(null, upd);
    }

    /** 一次工作流替换的进行态（草稿/已发布两份文本与命中标记）。 */
    private static final class RewriteState {
        String dsl;
        String pub;
        final boolean dslHit;
        final boolean pubHit;
        boolean any;
        boolean anyFail;

        RewriteState(String dsl, String pub, boolean dslHit, boolean pubHit) {
            this.dsl = dsl;
            this.pub = pub;
            this.dslHit = dslHit;
            this.pubHit = pubHit;
        }
    }

    /** 两份 DSL 文本里出现过的该前缀引用去重（同一模型被多个节点用只算一次替换动作） */
    private static List<String> distinctRefs(Pattern pat, String dsl, String pub) {
        List<String> out = new ArrayList<>();
        for (String src : new String[]{dsl, pub}) {
            Matcher m = pat.matcher(src);
            while (m.find()) {
                String full = m.group(0).substring(1, m.group(0).length() - 1);
                if (!out.contains(full)){ out.add(full); }
            }
        }
        return out;
    }

    private static String modelIdOf(String ref) {
        if (ref == null){ return null; }
        int i = ref.indexOf('/');
        return i < 0 || i == ref.length() - 1 ? null : ref.substring(i + 1);
    }
}
