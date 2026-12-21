package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KbFeedbackMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KbFeedback;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.kb.KbFeedbackVo;
import com.wenqu.ai.vo.kb.KbMissVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 知识库引用反馈写入：新知识库引用反馈、对话引用反馈（反查 kbId）与「试检索无命中」记录。
 * 从 {@link KbInsightsService} 拆出：可读性校验仍由服务在入口完成，本类只负责数据落库。
 */
@Component
@RequiredArgsConstructor
public class KbCitationFeedbackWriter {

    private final KbFeedbackMapper feedbackMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;
    private final KnowledgeBaseService kbService;

    /** 记录一条引用反馈；kbId 由调用方反查并完成可读性校验 */
    public KbFeedbackVo feedback(String kbId, Map<String, Object> body) {
        String knowledgeId = strOrEmpty(body, "knowledgeId");
        String docId = strOrEmpty(body, "docId");
        boolean useful = parseUseful(body.get("useful"));
        if (!knowledgeId.isBlank()) {
            Knowledge k = knowledgeMapper.selectById(knowledgeId);
            if (k == null){ throw new BizException("知识块不存在"); }
            if (docId.isBlank() && k.getDocId() != null){ docId = String.valueOf(k.getDocId()); }
        }
        String question = parseQuestion(body);
        KbFeedback f = new KbFeedback();
        f.setKbId(kbId);
        f.setKnowledgeId(knowledgeId.isBlank() ? null : knowledgeId);
        f.setDocId(docId.isBlank() ? null : docId);
        f.setQuestion(question == null || question.isEmpty() ? null : question);
        f.setUseful(useful ? 1 : 0);
        f.setUid(RequestUser.uid());
        f.setCreateTime(LocalDateTime.now());
        feedbackMapper.insert(f);
        return new KbFeedbackVo(f.getId(), useful ? 1 : 0);
    }

    /**
     * 对话引用反馈的 kbId 反查：前端只带 knowledgeId/docId，kbId 由文档归属反查。
     * 返回定位到的知识库 id；无法定位时抛业务异常。
     */
    public String resolveKbId(Map<String, Object> body) {
        String knowledgeId = strOrEmpty(body, "knowledgeId");
        String docId = strOrEmpty(body, "docId");
        if (knowledgeId.isBlank() && docId.isBlank()){ throw new BizException("缺少引用信息"); }
        if (docId.isBlank() && !knowledgeId.isBlank()) {
            Knowledge k = knowledgeMapper.selectById(knowledgeId);
            if (k == null){ throw new BizException("知识块不存在"); }
            if (k.getDocId() != null){ docId = String.valueOf(k.getDocId()); }
        }
        String kbId = resolveFromDoc(docId);
        if (kbId == null || kbId.isBlank()){ kbId = kbService.defaultId(RequestUser.uid()); }
        if (kbId == null || kbId.isBlank()){ throw new BizException("无法定位引用所属知识库"); }
        return kbId;
    }

    private String resolveFromDoc(String docId) {
        if (docId.isBlank()){ return null; }
        AiDocument doc = documentMapper.selectById(docId);
        return doc != null && doc.getKbId() != null && !doc.getKbId().isBlank() ? doc.getKbId() : null;
    }

    /**
     * 记录一次「试检索无命中」：只存问题，不绑定知识块。
     * 与引用差评同表（useful=0），进未命中列表供评测沉淀。
     */
    public KbMissVo recordMiss(String kbId, Map<String, Object> body) {
        String question = strOrEmpty(body, "question").trim();
        if (question.isEmpty()){ throw new BizException("缺少问题"); }
        if (question.length() > 500){ question = question.substring(0, 500); }
        KbFeedback f = new KbFeedback();
        f.setKbId(kbId);
        f.setQuestion(question);
        f.setUseful(0);
        f.setUid(RequestUser.uid());
        f.setCreateTime(LocalDateTime.now());
        feedbackMapper.insert(f);
        return new KbMissVo(f.getId());
    }

    private static String strOrEmpty(Map<String, Object> body, String key) {
        return body.get(key) == null ? "" : String.valueOf(body.get(key));
    }

    private static boolean parseUseful(Object value) {
        return !("false".equalsIgnoreCase(String.valueOf(value)) || Integer.valueOf(0).equals(value));
    }

    private static String parseQuestion(Map<String, Object> body) {
        String question = body.get("question") == null ? null : String.valueOf(body.get("question")).trim();
        if (question != null && question.length() > 500){ question = question.substring(0, 500); }
        return question;
    }
}
