package com.wenqu.ai.service.evalgovapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.RetrievalEvalGovernanceScanRequest;
import com.wenqu.ai.service.eval.RetrievalEvalGovernanceService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 检索评估标签治理查询与扫描编排。 */
@Service
@RequiredArgsConstructor
public class RetrievalEvalGovernanceWebService {

    private final RetrievalEvalGovernanceService governanceService;

    public ResultJson latest(String scopeKbId) {
        return ResultJson.ok(governanceService.latest(scopeKbId));
    }

    public ResultJson scan(RetrievalEvalGovernanceScanRequest body) {
        Object raw = body == null ? null : body.getScopeKbId();
        String scopeKbId = raw == null ? null : String.valueOf(raw);
        return ResultJson.ok(governanceService.scan(scopeKbId, RequestUser.uid()));
    }
}
