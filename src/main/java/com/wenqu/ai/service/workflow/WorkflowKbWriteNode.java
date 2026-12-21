package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.AiDocument;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import com.wenqu.ai.service.document.DocumentService;

/**
 * 工作流知识写入节点体：把上游文本提交进知识库（走 {@link DocumentService#ingestText} 全套入库管线）。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowKbWriteNode {

    private final DocumentService documentService;
    private final WorkflowEventChainRegistry eventChainRegistry;
    private final WorkflowRuntimeSupport runtimeSupport;

    // ---- kb_write（知识写入，与 retrieval 成读→加工→写回闭环） ----

    /**
     * 知识写入节点：把上游文本提交进知识库（走 {@link DocumentService#ingestText} 全套入库管线）。
     * 入库解析<b>异步</b>进行——节点语义是「提交」：docId 提交即定可被下游引用，run 收口不等待解析完成。
     * <p>
     * 权限在 ingestText 内 fail-loud（只有库创建者可写，自动化入口从严）；身份经 {@code withReplay}
     * 重放为运行发起人（ingestText 内部读 RequestUser 的口径与 upload 一致）。
     * <p>
     * 事件防环：本节点写入的文档登记进 {@link WorkflowEventChainRegistry}（链深 = 本 run 深度 + 1），
     * 文档解析完成事件再触发订阅工作流时按链深熔断——「写入→解析→再触发」的自环跑到上限自动停。
     */
    Function<OverAllState, WorkflowEngine.NodeOut> kbWriteBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String kbId = WorkflowNodeConfig.cfgStr(n, "kbId", true);
            String mode = WorkflowNodeConfig.cfgStr(n, "mode", false);
            boolean update = "update".equalsIgnoreCase(mode);
            String title = renderCfg(n, "title", !update, ctx, state);
            String content = renderCfg(n, "content", true, ctx, state);
            String docIdRef = WorkflowNodeConfig.cfgStr(n, "docId", false);
            docIdRef = WorkflowExprSupport.render(docIdRef, ref -> WorkflowExprSupport.resolveRef(ref, ctx, state));
            String finalDocIdRef = docIdRef;
            AiDocument doc = runtimeSupport.withReplay(ctx, () -> ingest(n,
                    new IngestSpec(title, content, kbId, mode, finalDocIdRef)));
            // 链深登记：外部上传的文档无登记按 1 层起算（见 registry.chainDepth）
            eventChainRegistry.registerWrittenDoc(doc.getId(), WorkflowExprSupport.chainDepthOf(ctx) + 1);
            Map<String, Object> trace = new LinkedHashMap<>();
            trace.put("kbId", kbId);
            trace.put("mode", update ? "update" : "create");
            if (update){ trace.put("docId", doc.getId()); }
            return new WorkflowEngine.NodeOut(Map.of("docId", doc.getId(),
                            "fileName", doc.getFileName() == null ? "" : doc.getFileName(),
                            "status", "submitted"),
                    null, null, trace);
        };
    }

    private static String renderCfg(WorkflowDsl.Node n, String key, boolean required,
                                    WorkflowRunCtx ctx, OverAllState state) {
        return WorkflowExprSupport.render(WorkflowNodeConfig.cfgStr(n, key, required),
                ref -> WorkflowExprSupport.resolveRef(ref, ctx, state));
    }

    private record IngestSpec(String title, String content, String kbId, String mode, String docIdRef) {
    }

    /** 调 ingestText 并把非业务异常包成节点级失败文案。 */
    private AiDocument ingest(WorkflowDsl.Node n, IngestSpec spec) {
        try {
            return documentService.ingestText(spec.title(), spec.content(), spec.kbId(), spec.mode(),
                    spec.docIdRef());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("节点「" + n.getId() + "」知识写入失败：" + e.getMessage());
        }
    }
}
