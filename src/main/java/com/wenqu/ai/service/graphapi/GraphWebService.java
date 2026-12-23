package com.wenqu.ai.service.graphapi;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.knowledge.GraphDocMigration;
import com.wenqu.ai.service.knowledge.GraphRagService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.graph.GraphBuildVo;
import com.wenqu.ai.vo.graph.GraphChunkVo;
import com.wenqu.ai.vo.graph.GraphClearVo;
import com.wenqu.ai.vo.graph.GraphEntityDetailVo;
import com.wenqu.ai.vo.graph.GraphNeighborVo;
import com.wenqu.ai.vo.graph.GraphRebuildTypesVo;
import com.wenqu.ai.vo.graph.GraphRepairVo;
import com.wenqu.ai.vo.graph.GraphSearchHitVo;
import com.wenqu.ai.vo.graph.GraphStatusVo;
import com.wenqu.ai.vo.graph.GraphTriplesVo;
import com.wenqu.ai.vo.graph.GraphViewVo;
import lombok.RequiredArgsConstructor;

/** GraphRAG 管理端点权限守卫与操作编排。 */
@Service
@RequiredArgsConstructor
public class GraphWebService {

    private final GraphRagService graphRagService;
    private final GraphDocMigration graphDocMigration;
    private final KnowledgeBaseService kbService;
    private final ResourceVisibilityService visibility;
    private final RoleService roleService;
    private final TaskEventHub taskEventHub;

    public ResultJson<GraphBuildVo> build(String kbId) {
        requireManage(kbId);
        return ResultJson.ok(graphRagService.build(kbId));
    }

    public ResultJson<GraphRebuildTypesVo> rebuildTypes(String kbId) {
        requireManage(kbId);
        return ResultJson.ok(graphRagService.rebuildTypes(kbId));
    }

    public SseEmitter stream(String kbId) {
        requireRead(kbId);
        return taskEventHub.subscribe(TaskChannels.graph(kbId));
    }

    public ResultJson<GraphStatusVo> status(String kbId) {
        requireRead(kbId);
        return ResultJson.ok(graphRagService.status(kbId));
    }

    public ResultJson<GraphTriplesVo> triples(String kbId, int page, int size) {
        requireRead(kbId);
        return ResultJson.ok(graphRagService.triples(kbId, page, size));
    }

    public ResultJson<GraphViewVo> view(String kbId, int limit) {
        requireRead(kbId);
        return ResultJson.ok(graphRagService.view(kbId, limit));
    }

    public ResultJson<GraphEntityDetailVo> entity(String kbId, String entityId) {
        requireRead(kbId);
        return ResultJson.ok(graphRagService.entityDetail(kbId, entityId));
    }

    public ResultJson<GraphNeighborVo> neighbor(String kbId, String entityId) {
        requireRead(kbId);
        return ResultJson.ok(graphRagService.neighbor(kbId, entityId));
    }

    public ResultJson<List<GraphSearchHitVo>> search(String kbId, String q) {
        requireRead(kbId);
        return ResultJson.ok(graphRagService.search(kbId, q));
    }

    public ResultJson<GraphChunkVo> chunk(String kbId, String chunkId) {
        requireRead(kbId);
        return ResultJson.ok(graphRagService.chunk(kbId, chunkId));
    }

    public ResultJson<GraphClearVo> clear(String kbId) {
        requireManage(kbId);
        return ResultJson.ok(graphRagService.clear(kbId));
    }

    public ResultJson<GraphRepairVo> repairMoved() {
        return ResultJson.ok(graphDocMigration.repairMovedDocsGraph());
    }

    private ResourceVisibilityService.Principal principal() {
        return new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    private boolean admin() {
        return roleService.isAdminAny(RequestUser.roles());
    }

    private KnowledgeBase mustGet(String kbId) {
        KnowledgeBase kb = kbService.get(kbId);
        if (kb == null){ throw new BizException("知识库不存在"); }
        return kb;
    }

    private void requireRead(String kbId) {
        KnowledgeBase kb = mustGet(kbId);
        if (!visibility.canReadKbManagement(principal(), kb.getBuiltin(), kb.getCreatedBy(), admin())) {
            throw new BizException("无权查看该知识库的图谱");
        }
    }

    private void requireManage(String kbId) {
        KnowledgeBase kb = mustGet(kbId);
        if (kb.getBuiltin() != null && kb.getBuiltin() == 1) {
            if (!admin()){ throw new BizException("官方内置知识库的图谱仅管理员可维护"); }
            return;
        }
        if (!visibility.canManage(principal(), kb.getCreatedBy())) {
            throw new BizException("仅可管理自己创建的知识库的图谱");
        }
    }
}
