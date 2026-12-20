package com.wenqu.ai.service.agents;

import com.wenqu.ai.dto.AgentBatchDeleteRequest;
import com.wenqu.ai.dto.AgentPreviewHttpToolsRequest;
import com.wenqu.ai.dto.AgentRollbackRequest;
import com.wenqu.ai.dto.AgentSaveRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.AgentService;
import com.wenqu.ai.service.httptool.HttpToolService;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.vo.agent.AgentIdVo;
import com.wenqu.ai.vo.agent.AgentPreviewHttpToolsVo;
import com.wenqu.ai.vo.agent.AgentRollbackVo;
import com.wenqu.ai.vo.agent.AgentSetDefaultVo;
import com.wenqu.ai.vo.agent.AgentVersionVo;
import com.wenqu.ai.vo.agent.AgentVo;
import com.wenqu.ai.vo.common.BatchFailureVo;
import com.wenqu.ai.vo.common.BatchResultVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 智能体配置写操作：HTTP 工具预览、新建/编辑/删除、版本列表/回滚、批量删除、设为默认。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class AgentCommandService {

    private final AgentService agentService;
    private final HttpToolService httpToolService;

    public ResultJson<AgentPreviewHttpToolsVo> previewHttpTools(AgentPreviewHttpToolsRequest body) {
        Object spec = body == null ? null : body.getSpec();
        return ResultJson.ok(httpToolService.preview(spec == null ? "" : String.valueOf(spec)));
    }

    public ResultJson<AgentVo> create(AgentSaveRequest body) {
        return ResultJson.ok(AgentVo.from(agentService.create(body == null ? Map.of() : body.toMap())));
    }

    public ResultJson<AgentVo> update(String id, AgentSaveRequest body) {
        if (!canManage(id)) {
            return ResultJson.error("仅可管理自己创建或被授权管理的智能体");
        }
        return ResultJson.ok(AgentVo.from(agentService.update(id, body == null ? Map.of() : body.toMap())));
    }

    public ResultJson<AgentIdVo> delete(String id) {
        if (!canManage(id)) {
            return ResultJson.error("仅可管理自己创建或被授权管理的智能体");
        }
        agentService.delete(id);
        return ResultJson.ok(new AgentIdVo(id));
    }

    public ResultJson<List<AgentVersionVo>> versions(String id) {
        if (!canManage(id)) {
            return ResultJson.error("仅可管理自己创建或被授权管理的智能体");
        }
        return ResultJson.ok(agentService.listVersions(id));
    }

    public ResultJson<AgentRollbackVo> rollback(String id, AgentRollbackRequest body) {
        if (!canManage(id)) {
            return ResultJson.error("仅可管理自己创建或被授权管理的智能体");
        }
        Object v = body == null ? null : body.getVersion();
        if (v == null) {
            return ResultJson.error("请指定要回滚的版本号");
        }
        int target;
        try {
            target = Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return ResultJson.error("版本号不合法：" + v);
        }
        return ResultJson.ok(agentService.rollback(id, target));
    }

    public ResultJson<BatchResultVo> batchDelete(AgentBatchDeleteRequest body) {
        List<String> ids = body == null || body.getIds() == null ? List.of()
                : body.getIds().stream().map(String::valueOf).toList();
        if (ids.isEmpty()) {
            return ResultJson.error("请先选择要删除的智能体");
        }
        List<String> succeeded = new ArrayList<>();
        List<BatchFailureVo> failed = new ArrayList<>();
        for (String id : ids) {
            Agent a = agentService.findReadable(id);
            if (a == null) {
                failed.add(BatchResults.failItemVo(id, null, "不存在或无权操作"));
                continue;
            }
            if (!agentService.manageable(a)) {
                failed.add(BatchResults.failItemVo(id, a.getName(), "仅可管理自己创建或被授权管理的智能体"));
                continue;
            }
            try {
                agentService.delete(id);
                succeeded.add(id);
            } catch (Exception e) {
                failed.add(BatchResults.failItemVo(id, a.getName(), BatchResults.errMsg(e)));
            }
        }
        return ResultJson.ok(BatchResults.resultVo(ids, succeeded, failed));
    }

    public ResultJson<AgentSetDefaultVo> setDefault(String id) {
        agentService.setDefault(id);
        return ResultJson.ok(new AgentSetDefaultVo(id, 1));
    }

    private boolean canManage(String id) {
        return agentService.manageable(agentService.findReadable(id));
    }
}
