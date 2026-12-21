package com.wenqu.ai.service.kbadmin;

import com.wenqu.ai.dto.KbFeedbackRequest;
import com.wenqu.ai.dto.KbProbeRequest;
import com.wenqu.ai.dto.KbRecordMissRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.knowledge.KbInsightsService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.vo.kb.KbAgentRefVo;
import com.wenqu.ai.vo.kb.KbFeedbackVo;
import com.wenqu.ai.vo.kb.KbInsightsVo;
import com.wenqu.ai.vo.kb.KbMissVo;
import com.wenqu.ai.vo.kb.KbOverviewVo;
import com.wenqu.ai.vo.kb.KbProbeVo;
import com.wenqu.ai.vo.kb.KbRowVo;
import com.wenqu.ai.vo.kb.KbUnmatchedVo;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 知识库只读查询：列表/详情（管理侧可见性）、概览/洞察/未命中/绑定智能体、试检索与反馈入口。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseQueryService {

    private final KnowledgeBaseAccessGuard guard;
    private final KnowledgeBaseService kbService;
    private final KbInsightsService kbInsightsService;

    public ResultJson<List<KbRowVo>> list() {
        String uid = RequestUser.uid();
        if (uid != null && !uid.isBlank()) {
            kbService.defaultId(uid);
        }
        List<KbRowVo> all = kbService.listWithCounts();
        all = all.stream().filter(m -> guard.canReadKbManagement(m.builtin(), m.createdBy())).toList();
        return ResultJson.ok(all);
    }

    public ResultJson<KbRowVo> get(String id) {
        KnowledgeBase kb = kbService.get(id);
        if (kb == null) {
            return ResultJson.error("知识库不存在");
        }
        if (!guard.canReadKbManagement(kb)) {
            return ResultJson.error("知识库不存在");
        }
        return ResultJson.ok(KbRowVo.of(kb, 0));
    }

    public ResultJson<KbOverviewVo> overview() {
        return ResultJson.ok(kbInsightsService.overview());
    }

    public ResultJson<KbInsightsVo> insights(String id, int days) {
        return ResultJson.ok(kbInsightsService.insights(id, days));
    }

    public ResultJson<List<KbUnmatchedVo>> unmatched(String id, int days) {
        return ResultJson.ok(kbInsightsService.unmatched(id, days));
    }

    public ResultJson<List<KbAgentRefVo>> agents(String id) {
        return ResultJson.ok(kbInsightsService.agents(id));
    }

    public ResultJson<KbProbeVo> probe(String id, KbProbeRequest body) {
        return ResultJson.ok(kbInsightsService.probe(id, body == null ? Map.of() : body.toMap()));
    }

    public ResultJson<KbFeedbackVo> feedback(String id, KbFeedbackRequest body) {
        return ResultJson.ok(kbInsightsService.feedback(id, body == null ? Map.of() : body.toMap()));
    }

    public ResultJson<KbFeedbackVo> feedbackByChunk(KbFeedbackRequest body) {
        return ResultJson.ok(kbInsightsService.feedbackByChunk(body == null ? Map.of() : body.toMap()));
    }

    public ResultJson<KbMissVo> recordMiss(String id, KbRecordMissRequest body) {
        return ResultJson.ok(kbInsightsService.recordMiss(id, body == null ? Map.of() : body.toMap()));
    }
}
