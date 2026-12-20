package com.wenqu.ai.service.kbadmin;

import com.wenqu.ai.dto.KbFeedbackRequest;
import com.wenqu.ai.dto.KbProbeRequest;
import com.wenqu.ai.dto.KbRecordMissRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.KbInsightsService;
import com.wenqu.ai.service.KnowledgeBaseService;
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

    public ResultJson list() {
        String uid = RequestUser.uid();
        if (uid != null && !uid.isBlank()) {
            kbService.defaultId(uid);
        }
        List<Map<String, Object>> all = kbService.listWithCounts();
        all = all.stream().filter(m -> guard.canReadKbManagement(
                (Integer) m.get("builtin"), (String) m.get("createdBy"))).toList();
        return ResultJson.ok(all);
    }

    public ResultJson get(String id) {
        KnowledgeBase kb = kbService.get(id);
        if (kb == null) {
            return ResultJson.error("知识库不存在");
        }
        if (!guard.canReadKbManagement(kb)) {
            return ResultJson.error("知识库不存在");
        }
        return ResultJson.ok(kb);
    }

    public ResultJson overview() {
        return ResultJson.ok(kbInsightsService.overview());
    }

    public ResultJson insights(String id, int days) {
        return ResultJson.ok(kbInsightsService.insights(id, days));
    }

    public ResultJson unmatched(String id, int days) {
        return ResultJson.ok(kbInsightsService.unmatched(id, days));
    }

    public ResultJson agents(String id) {
        return ResultJson.ok(kbInsightsService.agents(id));
    }

    public ResultJson probe(String id, KbProbeRequest body) {
        return ResultJson.ok(kbInsightsService.probe(id, body == null ? Map.of() : body.toMap()));
    }

    public ResultJson feedback(String id, KbFeedbackRequest body) {
        return ResultJson.ok(kbInsightsService.feedback(id, body == null ? Map.of() : body.toMap()));
    }

    public ResultJson feedbackByChunk(KbFeedbackRequest body) {
        return ResultJson.ok(kbInsightsService.feedbackByChunk(body == null ? Map.of() : body.toMap()));
    }

    public ResultJson recordMiss(String id, KbRecordMissRequest body) {
        return ResultJson.ok(kbInsightsService.recordMiss(id, body == null ? Map.of() : body.toMap()));
    }
}
