package com.wenqu.ai.controller;

import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.openapi.OpenApi;
import com.wenqu.ai.openapi.OpenApiScopes;
import com.wenqu.ai.service.openai.OpenAiEmbeddingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * OpenAI 兼容 Embeddings 端点：{@code POST /api/ai/v1/embeddings} 与可用向量模型清单。
 * <p>
 * 外部项目用任意 OpenAI SDK 把 base_url 指到问渠，就能以
 * {@code client.embeddings.create(input=[...], model="providerId/modelId")} 的语义
 * 借用问渠登记的向量模型——与 chat/completions、responses 同一 v1 命名空间、
 * 同一 API Key 通道、同一 scope 机制（本端点要求 {@code embedding}）。
 * <p>
 * 本类只做 HTTP 路由；解析、校验、调用、编码与计量在 {@link OpenAiEmbeddingService}。
 *
 * @author yuanke
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Embeddings（OpenAI 兼容）", description = "外部项目以 OpenAI SDK 语义调用问渠登记的向量模型")
public class OpenAiEmbeddingsController {

    private final OpenAiEmbeddingService embeddingService;

    @Operation(summary = "Embeddings（OpenAI 兼容）",
            description = "body: {\"input\": \"文本\" 或 [\"文本1\",\"文本2\"], \"model\": \"providerId/modelId\", "
                    + "\"encoding_format\": \"float\"(默认)|\"base64\", \"dimensions\": 可选}。"
                    + "model 为向量模型引用（必填，问渠向量按库绑定、无全局默认）；"
                    + "可用清单见 GET /api/ai/v1/models/embeddings。API Key 需开通 embedding scope")
    @OpenApi(scope = OpenApiScopes.EMBEDDING, summary = "Embeddings（OpenAI 兼容）")
    @PostMapping("/api/ai/v1/embeddings")
    public ResponseEntity<?> embeddings(@RequestBody JSONObject body) {
        return embeddingService.embeddings(body);
    }

    @Operation(summary = "可用向量模型清单",
            description = "当前身份可用的 embedding 模型（按归属过滤后的 enabled 供应商 × enabled 模型，"
                    + "分组结构含 ref=providerId/modelId 直接可作 embeddings 请求的 model 参数；不含 baseUrl/apiKey）")
    @OpenApi(scope = OpenApiScopes.EMBEDDING, summary = "可用向量模型清单")
    @GetMapping("/api/ai/v1/models/embeddings")
    public ResponseEntity<?> availableEmbeddingModels() {
        return embeddingService.availableEmbeddingModels();
    }
}
