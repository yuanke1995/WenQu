package com.wenqu.ai.service.eval;

import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.RetrievalEvalCase;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 检索评估用例的维度归属协作者：按期望知识块反查所属知识库与文档类型，供分段指标使用。
 *
 * <p>从 {@link RetrievalEvalRunner} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class RetrievalEvalCaseSegmentsBuilder {

    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;

    /** 用例 id → 知识库名 / 文档类型（查不到给"无期望/未知*"占位）。 */
    public CaseSegments build(List<RetrievalEvalCase> cases) {
        Map<String, String> kbOut = new HashMap<>();
        Map<String, String> typeOut = new HashMap<>();
        try {
            Set<String> knowledgeIds = new LinkedHashSet<>();
            for (RetrievalEvalCase c : cases){
                knowledgeIds.addAll(RetrievalEvalRunner.parseIds(c.getExpectedKnowledgeIds()));
            }
            if (knowledgeIds.isEmpty()){ return new CaseSegments(kbOut, typeOut); }
            List<Knowledge> ks = knowledgeMapper.selectBatchIds(knowledgeIds);
            Map<String, String> kidToDoc = ks.stream()
                    .filter(k -> k.getDocId() != null)
                    .collect(Collectors.toMap(Knowledge::getId, Knowledge::getDocId, (a, b) -> a));
            Set<String> docIds = new LinkedHashSet<>(kidToDoc.values());
            if (docIds.isEmpty()){ return new CaseSegments(kbOut, typeOut); }
            List<AiDocument> docs = documentMapper.selectBatchIds(docIds);
            Map<String, String> docToKb = docs.stream()
                    .filter(d -> d.getKbId() != null)
                    .collect(Collectors.toMap(AiDocument::getId, AiDocument::getKbId, (a, b) -> a));
            Map<String, String> docToType = docs.stream()
                    .filter(d -> d.getFileType() != null)
                    .collect(Collectors.toMap(AiDocument::getId, AiDocument::getFileType, (a, b) -> a));
            Set<String> kbIds = new LinkedHashSet<>(docToKb.values());
            Map<String, String> kbNames = kbIds.isEmpty() ? Map.of()
                    : knowledgeBaseMapper.selectBatchIds(kbIds).stream()
                    .collect(Collectors.toMap(KnowledgeBase::getId,
                            k -> k.getName() == null ? k.getId() : k.getName(), (a, b) -> a));
            for (RetrievalEvalCase c : cases) {
                List<String> expected = RetrievalEvalRunner.parseIds(c.getExpectedKnowledgeIds());
                String kbName = "无期望";
                String docType = "无期望";
                if (!expected.isEmpty()) {
                    String doc = kidToDoc.get(expected.get(0));
                    String kb = doc == null ? null : docToKb.get(doc);
                    kbName = kb == null ? "未知知识库" : kbNames.getOrDefault(kb, kb);
                    docType = doc == null ? "未知文档" : docToType.getOrDefault(doc, "未知文档");
                }
                kbOut.put(c.getId(), kbName);
                typeOut.put(c.getId(), docType);
            }
        } catch (Exception ignored) {
        }
        return new CaseSegments(kbOut, typeOut);
    }

    /** 分段维度：用例 id → 知识库名、用例 id → 文档类型。 */
    public record CaseSegments(Map<String, String> kb, Map<String, String> docType) {}
}
