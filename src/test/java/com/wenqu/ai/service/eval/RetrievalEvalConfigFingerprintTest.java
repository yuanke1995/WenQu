package com.wenqu.ai.service.eval;

import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.model.KnowledgeBase;

class RetrievalEvalConfigFingerprintTest {

    @Test
    void canonicalIsStableAcrossOrderAndSensitiveToRetrievalParams() {
        KnowledgeBase a = kb("kb-a", "{\"retrieval.vecThreshold\":\"0.3\"}");
        KnowledgeBase b = kb("kb-b", null);
        String before = fp(List.of(a, b));

        assertEquals(before, fp(List.of(b, a)));

        b.setQueryParams("{\"retrieval.vecThreshold\":\"0.5\"}");
        assertNotEquals(before, fp(List.of(a, b)));
    }

    @Test
    void displayOnlyFieldsDoNotChangeFingerprint() {
        KnowledgeBase a = kb("kb-a", null);
        String before = fp(List.of(a));

        a.setName("改名后的知识库");
        a.setDescription("只影响展示");

        assertEquals(before, fp(List.of(a)));
    }

    @Test
    void emptyScopeStillHasStableShortFingerprint() {
        String fp = RetrievalEvalConfigFingerprint.hash(
                RetrievalEvalConfigFingerprint.canonical(List.of()));

        assertEquals(16, fp.length());
        assertEquals(fp, RetrievalEvalConfigFingerprint.hash(
                RetrievalEvalConfigFingerprint.canonical(null)));
    }

    private static String fp(List<KnowledgeBase> kbs) {
        return RetrievalEvalConfigFingerprint.hash(RetrievalEvalConfigFingerprint.canonical(kbs));
    }

    private static KnowledgeBase kb(String id, String queryParams) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(id);
        kb.setQueryParams(queryParams);
        return kb;
    }
}
