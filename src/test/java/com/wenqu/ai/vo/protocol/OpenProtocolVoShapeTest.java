package com.wenqu.ai.vo.protocol;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.service.executor.ExecutorResponses;

/** R18 协议层内部 VO：JSON 键顺序与空值策略必须与原 Map 拼装完全一致。 */
class OpenProtocolVoShapeTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void openRunDetailKeepsKeyOrderAndNulls() throws Exception {
        String json = om.writeValueAsString(new OpenRunDetailVo("r1", "running", "s1", "a1",
                null, null, null, null, null, "req1", null));
        assertEquals("{\"runId\":\"r1\",\"status\":\"running\",\"sessionId\":\"s1\",\"agentId\":\"a1\","
                + "\"createdAt\":null,\"finishedAt\":null,\"errorCode\":null,\"errorMessage\":null,"
                + "\"answer\":null,\"requestId\":\"req1\"}", json);
    }

    @Test
    void openRunTerminalUsesOutputAndIdempotentOnlyWhenPresent() throws Exception {
        String json = om.writeValueAsString(new OpenRunTerminalVo("r1", "succeeded", "s1", "a1",
                "t0", "t1", null, null, Map.of("k", "v"), "req1", true));
        assertTrue(json.contains("\"errorMessage\":null,\"output\":{\"k\":\"v\"},\"requestId\":\"req1\","
                + "\"idempotent\":true}"));
        assertFalse(json.contains("answer"));
    }

    @Test
    void openRunControlResponsesMatchShape() throws Exception {
        assertEquals("{\"runId\":\"r1\",\"approvalId\":\"ap1\",\"kind\":\"tool\",\"decision\":\"approve\","
                        + "\"accepted\":true}",
                om.writeValueAsString(new OpenRunApprovalVo("r1", "ap1", "tool", "approve", true, null)));
        assertEquals("{\"runId\":\"r1\",\"count\":0,\"artifacts\":[]}",
                om.writeValueAsString(new OpenRunArtifactsVo("r1", 0, List.of())));
        assertEquals("{\"runId\":\"r1\",\"accepted\":true,\"messageId\":\"m1\"}",
                om.writeValueAsString(new OpenRunSteerVo("r1", true, "m1")));
        assertEquals("{\"runId\":\"r1\",\"stopped\":false,\"status\":\"succeeded\"}",
                om.writeValueAsString(new OpenRunStopVo("r1", false, "succeeded")));
    }

    @Test
    void executorEnvelopeAndDeviceCodeMatchShape() throws Exception {
        assertEquals("{\"success\":true,\"code\":200,\"msg\":\"ok\",\"data\":true}",
                om.writeValueAsString(ExecutorResponses.ok(true)));
        assertEquals("{\"success\":false,\"code\":403,\"msg\":\"denied\",\"data\":null}",
                om.writeValueAsString(ExecutorResponses.fail(403, "denied")));
        assertEquals("{\"status\":\"pending\",\"name\":\"mbp\"}",
                om.writeValueAsString(new ExecutorDeviceCodeVo("pending", "mbp", null, null, null)));
        assertEquals("{\"status\":\"approved\",\"name\":\"mbp\",\"token\":\"t\","
                        + "\"executorId\":\"e\",\"uid\":\"u\"}",
                om.writeValueAsString(new ExecutorDeviceCodeVo("approved", "mbp", "t", "e", "u")));
    }

    @Test
    void scimResourcesKeepRfcShape() throws Exception {
        assertEquals("{\"schemas\":[\"s\"],\"id\":\"u1\",\"userName\":\"u1\",\"displayName\":\"U\","
                        + "\"active\":true,\"meta\":{\"resourceType\":\"User\",\"location\":\"/Users/u1\"}}",
                om.writeValueAsString(new ScimUserVo(List.of("s"), "u1", "u1", "U", true, null,
                        new ScimMetaVo("User", "/Users/u1"))));
        assertEquals("{\"schemas\":[\"s\"],\"startIndex\":1,\"itemsPerPage\":0,\"totalResults\":0,"
                        + "\"Resources\":[]}",
                om.writeValueAsString(new ScimListVo<>(List.of("s"), 1, 0, 0, List.of())));
        assertEquals("{\"schemas\":[\"e\"],\"status\":\"404\",\"detail\":\"x\"}",
                om.writeValueAsString(new ScimErrorVo(List.of("e"), "404", "x")));
    }

    @Test
    void openApiMeUsageOmitsAbsentBranchOnly() throws Exception {
        String ok = om.writeValueAsString(new OpenApiMeUsageVo(true, 3L, 10L, null));
        assertEquals("{\"available\":true,\"calls\":3,\"tokens\":10}", ok);
        String fail = om.writeValueAsString(new OpenApiMeUsageVo(false, null, null, "n/a"));
        assertEquals("{\"available\":false,\"reason\":\"n/a\"}", fail);
    }
}
