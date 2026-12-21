package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.agentx.WenquAgentxTools;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.kb.KbAgentRefVo;
import com.wenqu.ai.vo.kb.KbArchiveVo;
import com.wenqu.ai.vo.kb.KbFeedbackVo;
import com.wenqu.ai.vo.kb.KbInsightsVo;
import com.wenqu.ai.vo.kb.KbMissVo;
import com.wenqu.ai.vo.kb.KbOverviewVo;
import com.wenqu.ai.vo.kb.KbProbeVo;
import com.wenqu.ai.vo.kb.KbRowVo;
import com.wenqu.ai.vo.kb.KbUnmatchedVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import com.wenqu.ai.service.org.RoleService;

/**
 * 知识库洞察：概览聚合、30 天趋势、未命中问题、绑定智能体、试检索、引用反馈与归档。
 * <p>
 * 所有方法都以「当前登录用户可读」为边界：官方内置库仅管理员级可见（与知识库管理页同口径），
 * 其余按资源可见性判定；检索类方法复用生产检索链路（含文档级 ACL 过滤），不另开越权通道。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KbInsightsService {

    private final KnowledgeBaseService kbService;
    private final ResourceVisibilityService visibility;
    private final RoleService roleService;
    private final KbInsightsAggregator insightsAggregator;
    private final KbInsightsAgentSupport agentSupport;
    private final KbProbeService probeService;
    private final KbCitationFeedbackWriter feedbackWriter;

    // ==================== 概览 ====================

    /**
     * 知识库列表 + 体检数据：文档状态分布、知识块、90 天命中、最近使用、绑定智能体数、图谱规模。
     * 一次 healthReport + 一次问答日志扫描，避免前端逐卡请求。
     */
    public KbOverviewVo overview() {
        List<KbRowVo> kbs = kbService.listWithCounts(true).stream()
                .filter(this::readableRow)
                .collect(Collectors.toList());
        return insightsAggregator.overview(kbs);
    }

    // ==================== 库洞察 ====================

    /** 单库洞察：健康分布、近 N 天趋势、Top 命中文档、未命中问题、最近活动 */
    public KbInsightsVo insights(String kbId, int days) {
        KnowledgeBase kb = requireReadable(kbId);
        int d = Math.max(1, Math.min(days, 90));
        return insightsAggregator.insights(kb, d);
    }

    /** 未命中问题（洞察的轻量子集，供抽屉 Tab / 一键加入评测） */
    public List<KbUnmatchedVo> unmatched(String kbId, int days) {
        return insights(kbId, days).unmatched();
    }

    // ==================== 绑定智能体 ====================

    /** 读当前用户可见、且会用这个库的智能体（删除影响面/卡片引用数） */
    public List<KbAgentRefVo> agents(String kbId) {
        KnowledgeBase kb = requireReadable(kbId);
        return agentSupport.agents(kb);
    }

    // ==================== 试检索 ====================

    /**
     * 试检索：只走检索/重排链路，不调用聊天模型，不产生回答费用。
     * 返回 topK 命中与分数、命中判定、耗时、召回/重排规模、降级告警。
     */
    public KbProbeVo probe(String kbId, Map<String, Object> body) {
        requireReadable(kbId);
        return probeService.probe(kbId, body);
    }

    // ==================== 归档 ====================

    /** 归档/恢复：归档时从全部智能体的知识库绑定中摘除该库（保留文档与向量，可恢复） */
    public KbArchiveVo archive(String kbId, boolean archived) {
        KnowledgeBase kb = kbService.get(kbId);
        if (kb == null || Integer.valueOf(1).equals(kb.getDeleted())){ throw new BizException("知识库不存在"); }
        if (Integer.valueOf(1).equals(kb.getIsDefault())){ throw new BizException("默认知识库不可归档"); }
        if (Integer.valueOf(1).equals(kb.getBuiltin())){ throw new BizException("官方内置知识库不可归档"); }
        kbService.setArchived(kbId, archived);
        int detached = archived ? agentSupport.detachFromAgents(kbId) : 0;
        return new KbArchiveVo(kbId, archived ? 1 : 0, detached);
    }

    // ==================== 引用反馈 ====================

    /** 记录一条引用反馈；kbId 由知识块反查，避免前端伪造归属 */
    public KbFeedbackVo feedback(String kbId, Map<String, Object> body) {
        requireReadable(kbId);
        return feedbackWriter.feedback(kbId, body);
    }

    /**
     * 对话引用反馈：前端只带 knowledgeId/docId，kbId 由文档归属反查。
     * 这样 SourceList 不必为了反馈而额外知道库 ID，也避免前端伪造归属。
     */
    public KbFeedbackVo feedbackByChunk(Map<String, Object> body) {
        String kbId = feedbackWriter.resolveKbId(body);
        return feedback(kbId, body);
    }

    /**
     * 记录一次「试检索无命中」：只存问题，不绑定知识块。
     * 与引用差评同表（useful=0），进未命中列表供评测沉淀。
     */
    public KbMissVo recordMiss(String kbId, Map<String, Object> body) {
        requireReadable(kbId);
        return feedbackWriter.recordMiss(kbId, body);
    }

    // ==================== 内部工具 ====================

    private ResourceVisibilityService.Principal principal() {
        return new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    private boolean admin() {
        return roleService.isAdminAny(RequestUser.roles());
    }

    private boolean readableRow(KbRowVo row) {
        return visibility.canReadKbManagement(principal(), row.builtin(), row.createdBy(), admin());
    }

    private KnowledgeBase requireReadable(String kbId) {
        KnowledgeBase kb = kbService.get(kbId);
        if (kb == null || Integer.valueOf(1).equals(kb.getDeleted())){ throw new BizException("知识库不存在"); }
        if (!visibility.canReadKbManagement(principal(), kb.getBuiltin(), kb.getCreatedBy(), admin())) {
            throw new BizException("知识库不存在");
        }
        return kb;
    }

    /**
     * 该智能体会不会用这个库：{@code "bound"}=显式绑定，{@code "default"}=内置「问渠」的动态范围，
     * {@code null}=不用。与运行时检索范围（{@code RetrievalScopeService}）同口径——
     * 内置「问渠」恒检索「使用者的默认库＋官方手册库」，按使用者动态解析、不落在
     * {@code knowledge_base_ids} 上，只认 CSV 会把它从每个库的影响面里漏掉。
     * 默认库每人一个，所以任何人的默认库都在这个范围内。
     * <p>静态纯判据（同 {@code WenquAgentxTools.blocksKnowledge}）：让这条口径可被单测钉住。
     */
    static String bindingKind(Agent a, KnowledgeBase kb) {
        if (WenquAgentxTools.blocksKnowledge(a)){ return null; }
        if (Integer.valueOf(1).equals(a.getIsBuiltin())) {
            return Integer.valueOf(1).equals(kb.getBuiltin())
                    || Integer.valueOf(1).equals(kb.getIsDefault()) ? "default" : null;
        }
        return binds(a, kb.getId()) ? "bound" : null;
    }

    private static boolean binds(Agent a, String kbId) {
        String csv = a.getKnowledgeBaseIds();
        if (csv == null || csv.isBlank()){ return false; }
        for (String id : csv.split(",")) {
            if (kbId.equals(id.trim())){ return true; }
        }
        return false;
    }
}
