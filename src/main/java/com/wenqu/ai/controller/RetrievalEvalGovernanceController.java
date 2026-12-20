package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.RetrievalEvalGovernanceScanRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.evalgovapi.RetrievalEvalGovernanceWebService;
import com.wenqu.ai.vo.eval.EvalGovernanceVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 检索评估标签治理：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.evalgovapi。 */
@Tag(name = "检索评估标签治理", description = "失效 gold、弱监督未确认、无答案误答的月度清单")
@RestController
@RequestMapping("/api/ai/eval/governance")
@RequiredArgsConstructor
public class RetrievalEvalGovernanceController {

    private final RetrievalEvalGovernanceWebService webService;

    @Operation(summary = "最近一次治理扫描", description = "无记录时 status=none；scopeKbId 为空表示全部评估集")
    @Permission("eval:read")
    @GetMapping("/latest")
    public ResultJson<EvalGovernanceVo> latest(@RequestParam(value = "scopeKbId", required = false) String scopeKbId) {
        return webService.latest(scopeKbId);
    }

    @Operation(summary = "立即扫描标签治理", description = "body: {scopeKbId?}；扫描结果落库并返回三类清单")
    @Permission("eval:write")
    @PostMapping("/scan")
    public ResultJson<EvalGovernanceVo> scan(@RequestBody(required = false) RetrievalEvalGovernanceScanRequest body) {
        return webService.scan(body);
    }
}
