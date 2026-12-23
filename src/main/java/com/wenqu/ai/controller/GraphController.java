package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.graphapi.GraphWebService;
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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * GraphRAG 管理端点：构建 / 状态 / 三元组浏览 / 清图。
 * <p>本类只做 HTTP 路由；资源归属与权限守卫在 service.graphapi.GraphWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/graph")
@RequiredArgsConstructor
@Tag(name = "GraphRAG", description = "知识图谱构建与管理（P1，库级开关默认关）")
public class GraphController {

    private final GraphWebService webService;

    @Operation(summary = "构建图谱（存量回溯）", description = "逐文档串行抽取该库全部生效文档；进度经 /status 查询，重复触发会被拒")
    @Permission("graph:build")
    @PostMapping("/{kbId}/build")
    public ResultJson<GraphBuildVo> build(@PathVariable("kbId") String kbId) {
        return webService.build(kbId);
    }

    @Operation(summary = "补全实体类型（重建抽取）", description = "清空本库抽取账本后强制重建图谱，让存量实体重新抽取 type；"
            + "会重新消耗抽取模型额度，仅在用户显式触发时执行")
    @Permission("graph:build")
    @PostMapping("/{kbId}/types/rebuild")
    public ResultJson<GraphRebuildTypesVo> rebuildTypes(@PathVariable("kbId") String kbId) {
        return webService.rebuildTypes(kbId);
    }

    @Operation(summary = "构建状态流", description = "按知识库订阅构建进度与完成事件；连上先回 ready 供对账")
    @Permission("graph:read")
    @GetMapping(value = "/{kbId}/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter stream(@PathVariable("kbId") String kbId) {
        return webService.stream(kbId);
    }

    @Operation(summary = "构建进度与图谱规模", description = "building/total/done/failed/extracted + 实体数/三元组数")
    @Permission("graph:read")
    @GetMapping("/{kbId}/status")
    public ResultJson<GraphStatusVo> status(@PathVariable("kbId") String kbId) {
        return webService.status(kbId);
    }

    @Operation(summary = "三元组浏览", description = "带实体名与来源文档名的分页列表（溯源核对用）")
    @Permission("graph:read")
    @GetMapping("/{kbId}/triples")
    public ResultJson<GraphTriplesVo> triples(@PathVariable("kbId") String kbId,
                              @RequestParam(value = "page", defaultValue = "1") int page,
                              @RequestParam(value = "size", defaultValue = "20") int size) {
        return webService.triples(kbId, page, size);
    }

    @Operation(summary = "图谱视图（§5 聚合）", description = "按关联度取前 N 个实体及其间关系（谓词聚合计数），画图专用数据；"
            + "超出前 N 时 truncated=true，定位走 /search + /neighbor")
    @Permission("graph:read")
    @GetMapping("/{kbId}/view")
    public ResultJson<GraphViewVo> view(@PathVariable("kbId") String kbId,
                           @RequestParam(value = "limit", defaultValue = "300") int limit) {
        return webService.view(kbId, limit);
    }

    @Operation(summary = "实体详情", description = "实体的全部三元组（主/客两侧），带来源文档与知识块定位（溯源跳块用）")
    @Permission("graph:read")
    @GetMapping("/{kbId}/entity/{entityId}")
    public ResultJson<GraphEntityDetailVo> entity(@PathVariable("kbId") String kbId,
        @PathVariable("entityId") String entityId) {
        return webService.entity(kbId, entityId);
    }

    @Operation(summary = "实体邻域子图", description = "以实体为中心的一跳邻域（nodes/edges 与 /view 同构）："
            + "搜索命中的实体不在默认视图内时，前端据此重渲染聚焦视图")
    @Permission("graph:read")
    @GetMapping("/{kbId}/neighbor/{entityId}")
    public ResultJson<GraphNeighborVo> neighbor(@PathVariable("kbId") String kbId,
        @PathVariable("entityId") String entityId) {
        return webService.neighbor(kbId, entityId);
    }

    @Operation(summary = "实体搜索", description = "按显示名/归一名模糊匹配（前 20 个，提及次数降序），图谱内定位入口")
    @Permission("graph:read")
    @GetMapping("/{kbId}/search")
    public ResultJson<List<GraphSearchHitVo>> search(@PathVariable("kbId") String kbId, @RequestParam("q") String q) {
        return webService.search(kbId, q);
    }

    @Operation(summary = "知识块内容", description = "按 chunkId 取块原文与所属文档（实体三元组「查看源块」弹层用）；跨库一律 404")
    @Permission("graph:read")
    @GetMapping("/{kbId}/chunk/{chunkId}")
    public ResultJson<GraphChunkVo> chunk(@PathVariable("kbId") String kbId, @PathVariable("chunkId") String chunkId) {
        return webService.chunk(kbId, chunkId);
    }

    @Operation(summary = "清空图谱", description = "删该库全部三元组/实体/抽取记录（显式动作；开关关闭不删数据）")
    @Permission("graph:delete")
    @DeleteMapping("/{kbId}")
    public ResultJson<GraphClearVo> clear(@PathVariable("kbId") String kbId) {
        return webService.clear(kbId);
    }

    @Operation(summary = "修复移动文档的图谱归属（存量）", description = "图谱随迁修复上线前被跨库移动过的文档，"
            + "三元组/实体仍挂在旧库：扫「三元组库 ≠ 文档现库」的数据逐文档迁移（与移动链路同一算法）。"
            + "幂等可重复执行，纯行级搬运不调 LLM。全库扫描无 kbId 可校验归属，仅管理员级可达（不标授权点）")
    @PostMapping("/repair-moved")
    public ResultJson<GraphRepairVo> repairMoved() {
        return webService.repairMoved();
    }
}
