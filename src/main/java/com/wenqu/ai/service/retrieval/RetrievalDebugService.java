package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.RetrievalDebugRequestBody;
import com.wenqu.ai.service.HybridRetrievalService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索调试编排：解析入参 → 范围/改写解析 → 检索 → 重排与相关性门，四步写入同一响应 Map。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class RetrievalDebugService {

    private final RetrievalDebugRequestParser requestParser;
    private final RetrievalDebugScopeResolver scopeResolver;
    private final RetrievalDebugRetrieval retrieval;
    private final RetrievalDebugRerankGate rerankGate;

    /** 执行完整检索调试链路并返回 ResultJson。 */
    public ResultJson debug(RetrievalDebugRequestBody body) {
        RetrievalDebugRequest req = requestParser.parse(body);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", req.question());
        RetrievalDebugContext ctx = scopeResolver.resolve(req, result);
        List<HybridRetrievalService.Hit> merged = retrieval.collect(ctx, result);
        rerankGate.apply(ctx, merged, result);
        return ResultJson.ok(result);
    }
}
