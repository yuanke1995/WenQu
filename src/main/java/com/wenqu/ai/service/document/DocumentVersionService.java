package com.wenqu.ai.service.document;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentVersionMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocumentVersion;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.vo.document.DocumentVersionVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 文档版本快照与回滚。
 * <p>
 * 从 {@link DocumentService} 抽出：版本是「解析产物的历史副本」，只依赖知识块表、版本表与向量写入，
 * 不参与解析状态机。回滚语义的关键约束（先向量化后行级切换、失败恢复原向量）都集中在本类，
 * 独立后这段最容易出错的逻辑有了明确的归属与阅读边界。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentVersionService {

    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentVersionMapper versionMapper;
    private final DocumentRollbackExecutor rollbackExecutor;

    /**
     * 保存文档当前知识块状态为版本快照（按 chunk_index 有序，快照含原 knowledgeId 便于回滚后可溯源）
     */
    public void saveSnapshot(String docId, int version) {
        List<Knowledge> chunks = knowledgeMapper.selectList(
                new LambdaQueryWrapper<Knowledge>()
                        .eq(Knowledge::getDocId, docId)
                        .orderByAsc(Knowledge::getChunkIndex));
        List<Map<String, Object>> snapshot = chunks.stream().map(k -> {
            Map<String, Object> m = new HashMap<>();
            m.put("id", k.getId());
            m.put("title", k.getTitle());
            m.put("content", k.getContent());
            m.put("titlePath", k.getTitlePath());
            m.put("images",
                    k.getImages() == null ? null : com.alibaba.fastjson2.JSON.parseArray(k.getImages(), String.class));
            return m;
        }).toList();

        // 同 (docId, version) 唯一：先删再插（重解析同版本覆盖）
        versionMapper.delete(new LambdaQueryWrapper<AiDocumentVersion>()
                .eq(AiDocumentVersion::getDocId, docId)
                .eq(AiDocumentVersion::getVersion, version));
        AiDocumentVersion v = new AiDocumentVersion();
        v.setDocId(docId);
        v.setVersion(version);
        v.setChunkCount(chunks.size());
        v.setSnapshotJson(JSON.toJSONString(snapshot));
        versionMapper.insert(v);
        log.info("[{}] 保存版本快照 v{}: {} chunks", docId, version, chunks.size());
    }

    /**
     * 文档版本列表（倒序）
     */
    public List<DocumentVersionVo> listVersions(String docId) {
        return versionMapper.selectList(
                        new LambdaQueryWrapper<AiDocumentVersion>()
                                .eq(AiDocumentVersion::getDocId, docId)
                                .orderByDesc(AiDocumentVersion::getVersion))
                .stream().map(v -> new DocumentVersionVo(v.getVersion(), v.getChunkCount(), v.getCreateTime()))
                .toList();
    }

    /**
     * 回滚到指定版本：先全量向量化快照内容（用最终 id 直接写入：与当前行同 id 的块自动覆盖旧向量、快照新增 id 落新向量），
     * 嵌入全部成功后再做行级切换（仅删除不在快照中的旧向量与旧行，按快照原 id 重建行 + 关键词索引）。
     * <p>
     * 相比"先物理清空再重建"：嵌入（外部模型调用，失败主因）失败时当前内容分毫未动，并按现存量行恢复向量；
     * 切换段全部为本地幂等操作，即使失败重试即可，不再出现"回滚到一半把当前可用内容毁掉"。
     * 已知边界：嵌入阶段同 id 向量已被快照内容覆盖，切换完成前对该文档的并发检索可能短暂命中快照语义
     * （行内容仍是旧版本），窗口仅限本方法执行期间。
     */
    public void rollback(String docId, int version) {
        rollbackExecutor.rollback(docId, version);
    }
}
