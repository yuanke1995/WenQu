package com.wenqu.ai.service.openai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.agents.DynamicEmbeddingModel;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.quota.QuotaSubjectResolver;
import com.wenqu.ai.service.ops.UsageLedgerService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TokenCounter;
import com.wenqu.ai.util.UsageAttr;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * OpenAI 兼容 Embeddings 端点的编排层：scope/限频/模型归属校验、input 解析、
 * 向量调用、结果编码与 usage 计量。协议形状与错误体复用 {@link OpenAiCompatProtocol}。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenAiEmbeddingService {

    private final DynamicEmbeddingModel embeddingModel;
    private final ModelRegistryService modelRegistryService;
    private final ApiKeyService apiKeyService;
    private final RateLimitService rateLimitService;
    private final UsageLedgerService usageLedgerService;

    /** 单批条数上限（对齐主流网关的批量口径，防单请求吃爆内存与供应商配额） */
    private static final int INPUT_MAX_COUNT = 256;
    /** 单条 token 上限（cl100k 计数；主流向量模型窗口普遍 ≥8192） */
    private static final int INPUT_MAX_TOKENS = 8192;

    /** 校验失败的统一信号，携带 HTTP 状态与 OpenAI 错误类型。 */
    private static final class EmbeddingReject extends RuntimeException {
        private final int status;
        private final String type;

        EmbeddingReject(int status, String type, String message) {
            super(message);
            this.status = status;
            this.type = type;
        }
    }

    private record ParsedInput(List<String> texts, long promptTokens) {
    }

    private record BuiltData(List<Map<String, Object>> data, int dimension) {
    }

    /** OpenAI 兼容 Embeddings：解析 → 校验 → 调用向量模型 → 编码返回并计费。 */
    public ResponseEntity<?> embeddings(JSONObject body) {
        long start = System.currentTimeMillis();
        String uid = RequestUser.uid();
        String apiKeyId = OpenAiCompatProtocol.requestApiKeyId();
        try {
            apiKeyService.requireScope(apiKeyId, ApiKeyService.SCOPE_EMBEDDING);
        } catch (BizException e) {
            return errorResponse(e.getCode(), "permission_error", e.getMessage());
        }
        try {
            rateLimitService.checkRateLimit("embedding", QuotaSubjectResolver.rateIdentityOrUser(apiKeyId, uid));
        } catch (BizException e) {
            return errorResponse(429, "rate_limit_error", e.getMessage());
        }
        try {
            String modelRef = requireModelRef(body);
            ModelRegistryService.ModelRoute route = resolveRoute(modelRef, uid);
            ParsedInput parsed = parseInput(body);
            boolean base64 = "base64".equalsIgnoreCase(body.getString("encoding_format"));
            Integer dimensions = body.getInteger("dimensions");
            EmbeddingResponse resp = callEmbedding(modelRef, route, parsed, dimensions, uid);
            BuiltData built = buildData(resp, parsed.texts().size(), base64);
            String modelCanonical = route.providerId() + "/" + route.modelId();
            long reportedTokens = recordUsage(uid, apiKeyId, modelCanonical, resp, parsed.promptTokens());
            Map<String, Object> out = buildOutput(built, modelCanonical, reportedTokens);
            log.info("[EMBEDDINGS] 完成: model={} uid={} key={} batch={} dim={} 耗时={}ms",
                    modelCanonical, uid, apiKeyId == null ? "-" : apiKeyId, parsed.texts().size(),
                    built.dimension(), System.currentTimeMillis() - start);
            return ResponseEntity.ok(out);
        } catch (EmbeddingReject e) {
            return errorResponse(e.status, e.type, e.getMessage());
        }
    }

    /** 当前身份可用的 embedding 模型清单。 */
    public ResponseEntity<?> availableEmbeddingModels() {
        try {
            return ResponseEntity.ok(Map.of(
                    "object", "list",
                    "data", modelRegistryService.available(ModelRegistryService.TYPE_EMBEDDING,
                            RequestUser.uid(), RequestUser.role())));
        } catch (RuntimeException e) {
            return errorResponse(500, "api_error", "模型清单获取失败：" + e.getMessage());
        }
    }

    private String requireModelRef(JSONObject body) {
        String modelRef = body.getString("model");
        if (modelRef == null || modelRef.isBlank()) {
            throw new EmbeddingReject(400, "invalid_request_error",
                    "model 必填，为向量模型引用 providerId/modelId"
                            + "（可用清单：GET /api/ai/v1/models/embeddings）");
        }
        return modelRef;
    }

    private ModelRegistryService.ModelRoute resolveRoute(String modelRef, String uid) {
        String trimmed = modelRef.trim();
        ModelRegistryService.ModelRoute route = modelRegistryService.resolveReference(trimmed);
        if (route == null) {
            throw new EmbeddingReject(400, "invalid_request_error",
                    "model 引用无效：「" + modelRef + "」，应为 providerId/modelId 格式"
                            + "（可用清单：GET /api/ai/v1/models/embeddings）");
        }
        // 归属闸：个人供应商只有登记人自己可用（与问答链路同一判据）
        try {
            modelRegistryService.assertUsable(trimmed, uid, RequestUser.role());
        } catch (BizException e) {
            throw new EmbeddingReject(403, "permission_error", e.getMessage());
        }
        return route;
    }

    /** input：string 或 string[]（OpenAI 还允许 token 数组，这里如实拒绝，不静默曲解语义）。 */
    private ParsedInput parseInput(JSONObject body) {
        List<String> texts = new ArrayList<>();
        Object raw = body.get("input");
        if (raw instanceof String s) {
            texts.add(s);
        } else if (raw instanceof JSONArray arr) {
            for (int i = 0; i < arr.size(); i++) {
                Object o = arr.get(i);
                if (!(o instanceof String s)) {
                    throw new EmbeddingReject(400, "invalid_request_error",
                            "input 数组只支持字符串元素（token 数组请调用方自行解码）");
                }
                texts.add(s);
            }
        } else {
            throw new EmbeddingReject(400, "invalid_request_error", "input 必填：字符串或字符串数组");
        }
        if (texts.isEmpty()) {
            throw new EmbeddingReject(400, "invalid_request_error", "input 不能为空数组");
        }
        if (texts.size() > INPUT_MAX_COUNT) {
            throw new EmbeddingReject(400, "invalid_request_error",
                    "input 条数超上限（最多 " + INPUT_MAX_COUNT + " 条）");
        }
        long promptTokens = 0;
        for (int i = 0; i < texts.size(); i++) {
            int tokens = TokenCounter.estimate(texts.get(i));
            if (tokens > INPUT_MAX_TOKENS) {
                throw new EmbeddingReject(400, "invalid_request_error",
                        "第 " + (i + 1) + " 条 input 超长（" + tokens
                                + " token，上限 " + INPUT_MAX_TOKENS + "）");
            }
            promptTokens += tokens;
        }
        return new ParsedInput(texts, promptTokens);
    }

    private EmbeddingResponse callEmbedding(String modelRef, ModelRegistryService.ModelRoute route,
                                            ParsedInput parsed, Integer dimensions, String uid) {
        try {
            var model = embeddingModel.forRef(modelRef.trim());
            OpenAiEmbeddingOptions.Builder opts = OpenAiEmbeddingOptions.builder().model(route.modelId());
            if (dimensions != null && dimensions > 0) {
                opts.dimensions(dimensions);
            }
            return model.call(new EmbeddingRequest(parsed.texts(), opts.build()));
        } catch (IllegalArgumentException e) {
            throw new EmbeddingReject(400, "invalid_request_error", e.getMessage());
        } catch (RuntimeException e) {
            log.warn("[EMBEDDINGS] 向量调用失败: model={} uid={} : {}", modelRef, uid, e.getMessage());
            throw new EmbeddingReject(502, "api_error", "向量模型调用失败：" + e.getMessage());
        }
    }

    private BuiltData buildData(EmbeddingResponse resp, int expected, boolean base64) {
        List<Embedding> results = resp == null ? List.of() : resp.getResults();
        if (results == null || results.size() != expected) {
            throw new EmbeddingReject(502, "api_error", "向量模型返回结果条数与请求不一致");
        }
        List<Map<String, Object>> data = new ArrayList<>();
        int dimension = 0;
        for (int i = 0; i < results.size(); i++) {
            float[] vec = results.get(i).getOutput();
            if (vec == null) {
                throw new EmbeddingReject(502, "api_error", "向量模型返回空向量（第 " + (i + 1) + " 条）");
            }
            dimension = vec.length;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("object", "embedding");
            item.put("index", i);
            if (base64) {
                item.put("embedding", OpenAiEmbeddingCodec.toBase64(vec));
            } else {
                List<Float> list = new ArrayList<>(vec.length);
                for (float v : vec) {
                    list.add(v);
                }
                item.put("embedding", list);
            }
            data.add(item);
        }
        return new BuiltData(data, dimension);
    }

    /** 计量：网关 usage 优先（真实值），缺失时按 BPE 估算兜底（estimated 标记非真实值）。 */
    private long recordUsage(String uid, String apiKeyId, String modelCanonical,
                             EmbeddingResponse resp, long estimatedTokens) {
        UsageAttr.Attr attr = new UsageAttr.Attr(uid, null, null, "embedding", apiKeyId);
        Usage usage = resp.getMetadata() == null ? null : resp.getMetadata().getUsage();
        long realPrompt = usage == null || usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        if (realPrompt > 0) {
            usageLedgerService.recordCall(attr, modelCanonical, usage);
            return realPrompt;
        }
        usageLedgerService.recordEstimated(attr, modelCanonical, estimatedTokens, 0);
        return estimatedTokens;
    }

    private Map<String, Object> buildOutput(BuiltData built, String modelCanonical, long tokens) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "list");
        out.put("data", built.data());
        out.put("model", modelCanonical);
        Map<String, Object> usageOut = new LinkedHashMap<>();
        usageOut.put("prompt_tokens", tokens);
        usageOut.put("total_tokens", tokens);
        out.put("usage", usageOut);
        if (built.dimension() > 0) {
            out.put("dimension", built.dimension());
        }
        return out;
    }

    /** OpenAI 风格错误体（SDK 按 error.message/type 展示，与 chat/completions 端点同一形状）。 */
    private ResponseEntity<?> errorResponse(int status, String type, String message) {
        String msg = message == null ? "调用失败" : message;
        return ResponseEntity.status(status).body(OpenAiCompatProtocol.error(type, msg));
    }
}
