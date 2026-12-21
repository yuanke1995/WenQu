package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.KnowledgeBase;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * 检索评估的「配置指纹」（P3）：把影响召回结果的库级配置压成一个短哈希。
 *
 * <p>自动体检落报告时记录当时的指纹；看板读取时再算一次当前指纹，两者不同即说明
 * 检索参数、解析参数、向量模型或 GraphRAG 配置在两次体检之间变过，此时的旧指标
 * 不能代表线上现状，应提示先预跑一轮。</p>
 *
 * <p>只取影响召回/切块的字段，不含库名、描述、更新时间——改名字不应触发「配置已变更」。
 * 指纹按库 ID 排序后计算，库顺序变化不影响结果。</p>
 */
public final class RetrievalEvalConfigFingerprint {

    private RetrievalEvalConfigFingerprint() {
    }

    /** 当前生效配置的指纹。scopeKbId 为空表示评估集覆盖全部知识库。 */
    public static String of(String scopeKbId, KnowledgeBaseMapper knowledgeBaseMapper) {
        return hash(canonical(load(scopeKbId, knowledgeBaseMapper)));
    }

    private static List<KnowledgeBase> load(String scopeKbId, KnowledgeBaseMapper knowledgeBaseMapper) {
        if (scopeKbId != null && !scopeKbId.isBlank()) {
            KnowledgeBase kb = knowledgeBaseMapper.selectById(scopeKbId.trim());
            return kb == null ? List.of() : List.of(kb);
        }
        return knowledgeBaseMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getDeleted, 0)
                .and(w -> w.eq(KnowledgeBase::getArchived, 0).or().isNull(KnowledgeBase::getArchived)));
    }

    /** 稳定文本：一库一行，字段按固定顺序，行按库 ID 排序。 */
    static String canonical(List<KnowledgeBase> kbs) {
        if (kbs == null || kbs.isEmpty()){ return ""; }
        List<String> rows = new ArrayList<>(kbs.size());
        for (KnowledgeBase kb : kbs) {
            rows.add(String.join("|",
                    nz(kb.getId()),
                    nz(kb.getQueryParams()),
                    nz(kb.getParseParams()),
                    nz(kb.getEmbeddingRef()),
                    nz(kb.getGraphEnabled()),
                    nz(kb.getGraphModelRef())));
        }
        rows.sort(Comparator.naturalOrder());
        return String.join("\n", rows);
    }

    static String hash(String canonical) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            return Integer.toHexString(canonical.hashCode());
        }
    }

    private static String nz(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
