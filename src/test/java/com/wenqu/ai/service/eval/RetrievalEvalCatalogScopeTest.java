package com.wenqu.ai.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import com.alibaba.fastjson2.JSONObject;

/** 用例写入范围解析：单库范围内新建/导入必须落到该库评估集，不能回落全库集。 */
class RetrievalEvalCatalogScopeTest {

    @Test
    void explicitSetIdWins() {
        JSONObject body = JSONObject.of("setId", "set-scope", "scopeKbId", "kb-1");
        assertThat(RetrievalEvalCatalogService.mutationScope(body).setId()).isEqualTo("set-scope");
    }

    @Test
    void scopeKbIdIsKeptWhenNoSetId() {
        JSONObject body = JSONObject.of("scopeKbId", "kb-1");
        RetrievalEvalCatalogService.MutationScope scope = RetrievalEvalCatalogService.mutationScope(body);
        assertThat(scope.setId()).isNull();
        assertThat(scope.scopeKbId()).isEqualTo("kb-1");
    }

    @Test
    void blankValuesFallBackToGlobalSet() {
        JSONObject body = JSONObject.of("setId", "  ", "scopeKbId", "");
        RetrievalEvalCatalogService.MutationScope scope = RetrievalEvalCatalogService.mutationScope(body);
        assertThat(scope.setId()).isNull();
        assertThat(scope.scopeKbId()).isNull();
    }

    @Test
    void missingBodyKeepsLegacyGlobalBehavior() {
        RetrievalEvalCatalogService.MutationScope scope = RetrievalEvalCatalogService.mutationScope(null);
        assertThat(scope.setId()).isNull();
        assertThat(scope.scopeKbId()).isNull();
    }
}
