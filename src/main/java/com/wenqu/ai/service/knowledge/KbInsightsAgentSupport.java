package com.wenqu.ai.service.knowledge;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agentx.WenquAgentxTools;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.vo.kb.KbAgentRefVo;
import com.wenqu.ai.vo.kb.KbRowVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.wenqu.ai.service.agents.AgentBindingService;
import com.wenqu.ai.service.agents.AgentService;

/**
 * 知识库洞察里的智能体维度：绑定该库的智能体列表、各库引用数统计与归档时的绑定摘除。
 * 从 {@link KbInsightsService} 拆出，保持能力绑定切换（applyTo/syncFromAgent）集中在一处。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KbInsightsAgentSupport {

    private final AgentService agentService;
    private final AgentMapper agentMapper;
    private final AgentBindingService bindingService;

    /** 读当前用户可见、且会用这个库的智能体（删除影响面/卡片引用数） */
    public List<KbAgentRefVo> agents(KnowledgeBase kb) {
        List<KbAgentRefVo> out = new ArrayList<>();
        for (Agent a : agentService.list()) {
            String kind = KbInsightsService.bindingKind(a, kb);
            if (kind == null){ continue; }
            out.add(new KbAgentRefVo(a.getId(), a.getName(), a.getIcon(), a.getDescription(),
                    a.getIsBuiltin(), kind));
        }
        return out;
    }

    /** 按知识库统计引用它的智能体数（内置智能体计入所有内置/默认库） */
    public Map<String, Integer> agentRefsByKb(List<KbRowVo> kbs) {
        Map<String, Integer> out = new HashMap<>();
        Set<String> builtinScoped = kbs.stream()
                .filter(m -> Integer.valueOf(1).equals(m.builtin())
                        || Integer.valueOf(1).equals(m.isDefault()))
                .map(KbRowVo::id)
                .collect(Collectors.toSet());
        try {
            for (Agent a : agentMapper.selectList(new LambdaQueryWrapper<Agent>())) {
                bindingService.applyTo(a);   // 切读：能力列以绑定表为准
                if (WenquAgentxTools.blocksKnowledge(a)){ continue; }
                if (Integer.valueOf(1).equals(a.getIsBuiltin())) {
                    for (String kbId : builtinScoped){ out.merge(kbId, 1, Integer::sum); }
                    continue;
                }
                String csv = a.getKnowledgeBaseIds();
                if (csv == null || csv.isBlank()){ continue; }
                for (String id : csv.split(",")) {
                    String kbId = id.trim();
                    if (!kbId.isEmpty()){ out.merge(kbId, 1, Integer::sum); }
                }
            }
        } catch (Exception e) {
            log.warn("统计知识库绑定智能体失败: {}", e.getMessage());
        }
        return out;
    }

    /** 归档时从全部智能体的知识库绑定中摘除该库，返回变更的智能体数 */
    public int detachFromAgents(String kbId) {
        int changed = 0;
        try {
            for (Agent a : agentMapper.selectList(new LambdaQueryWrapper<Agent>())) {
                bindingService.applyTo(a);   // 切读：能力列以绑定表为准
                String csv = a.getKnowledgeBaseIds();
                if (csv == null || csv.isBlank()){ continue; }
                List<String> kept = new ArrayList<>();
                boolean hit = false;
                for (String id : csv.split(",")) {
                    String t = id.trim();
                    if (t.isEmpty()){ continue; }
                    if (t.equals(kbId)){ hit = true; }
                    else { kept.add(t); }
                }
                if (!hit){ continue; }
                a.setKnowledgeBaseIds(String.join(",", new LinkedHashSet<>(kept)));
                agentMapper.updateById(a);
                bindingService.syncFromAgent(a);   // 双写：绑定表同步
                changed++;
            }
        } catch (Exception e) {
            log.warn("归档时摘除智能体绑定失败: kbId={} {}", kbId, e.getMessage());
        }
        return changed;
    }
}
