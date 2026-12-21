package com.wenqu.ai.controller;

import com.wenqu.ai.dto.KbCreateRequest;
import com.wenqu.ai.dto.KbRetrievalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.openapi.OpenApi;
import com.wenqu.ai.openapi.OpenApiScopes;
import com.wenqu.ai.service.kbapi.KbApiQueryService;
import com.wenqu.ai.service.kbapi.KbApiWriteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 知识库对外 API（v1 命名空间）：检索（只读）+ 库管理（读/写按 scope 分层）。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；scope/可见性、检索与写入编排在 service.kbapi 下服务。
 *
 * @author yuanke
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "知识库对外 API", description = "外部项目检索/管理问渠知识库（v1，按 scope 分层）")
public class KbApiController {

    private final KbApiQueryService queryService;
    private final KbApiWriteService writeService;

    @Operation(summary = "知识检索（混合检索直通）",
            description = "body: {\"query\": 必填, \"knowledgeBaseIds\": [\"kbId\"](可选，空=本人可见全部库), "
                    + "\"topK\": 1-50(默认 20), \"minScore\": 0-1(可选，按融合分过滤)}。"
                    + "返回按融合分降序的知识块（含来源文档/库/块序号），不执行重排。"
                    + "API Key 需开通 kb.read scope")
    @OpenApi(scope = OpenApiScopes.KB_READ, summary = "知识检索（混合检索直通）")
    @PostMapping("/api/ai/v1/retrieval")
    public ResultJson<Map<String, Object>> retrieval(@RequestBody KbRetrievalRequest body) {
        return queryService.retrieval(body);
    }

    @Operation(summary = "知识库列表",
            description = "本人可见的知识库（谁建归谁，含个人默认库；官方内置库仅管理员级可见），"
                    + "含每库文档数。API Key 需 kb.read")
    @OpenApi(scope = OpenApiScopes.KB_READ, summary = "知识库列表")
    @GetMapping("/api/ai/v1/kbs")
    public ResultJson<Map<String, Object>> listKbs() {
        return queryService.listKbs();
    }

    @Operation(summary = "知识库详情",
            description = "仅可见库可查（不可见按不存在处理，不泄露存在性）。返回字段为对外精简视图。API Key 需 kb.read")
    @OpenApi(scope = OpenApiScopes.KB_READ, summary = "知识库详情")
    @GetMapping("/api/ai/v1/kbs/{id}")
    public ResultJson<Map<String, Object>> getKb(@PathVariable("id") String id) {
        return queryService.getKb(id);
    }

    @Operation(summary = "库内文档列表",
            description = "该库下本人可见的文档（状态：0 生效 / 1 弃用 / 2 解析中 / 3 解析失败，含进度与失败原因）。"
                    + "API Key 需 kb.read")
    @OpenApi(scope = OpenApiScopes.KB_READ, summary = "知识库文档列表与解析进度")
    @GetMapping("/api/ai/v1/kbs/{id}/documents")
    public ResultJson<Map<String, Object>> listDocs(@PathVariable("id") String id) {
        return queryService.listDocs(id);
    }

    @Operation(summary = "创建知识库",
            description = "body: {\"name\": 必填, \"description\": 可选, \"embeddingRef\": 必填（providerId/modelId，"
                    + "见 GET /api/ai/v1/models/embeddings）, \"icon\"/\"queryParams\"/\"parseParams\": 可选}。"
                    + "创建人=Key 签发人。API Key 需 kb.write")
    @OpenApi(scope = OpenApiScopes.KB_WRITE, summary = "创建知识库")
    @PostMapping("/api/ai/v1/kbs")
    public ResultJson<Map<String, Object>> createKb(@RequestBody KbCreateRequest body) {
        return writeService.createKb(body);
    }

    @Operation(summary = "上传文档到知识库",
            description = "multipart 传 file（docx/pdf/xlsx/ppt/pptx/txt/md/csv，与网页上传同一格式与大小闸）。"
                    + "同步返回文档行（status=2 解析中），解析/分块/向量化走后台队列，"
                    + "进度轮询 GET /api/ai/v1/kbs/{id}/documents。仅可向本人可管的库上传。API Key 需 kb.write")
    @OpenApi(scope = OpenApiScopes.KB_WRITE, summary = "上传文档")
    @PostMapping("/api/ai/v1/kbs/{id}/documents")
    public ResultJson<Map<String, Object>> uploadDoc(@PathVariable("id") String id,
                                @RequestParam("file") MultipartFile file,
                                @RequestParam(value = "description", required = false) String description)
            throws Exception {
        return writeService.uploadDoc(id, file, description);
    }
}
