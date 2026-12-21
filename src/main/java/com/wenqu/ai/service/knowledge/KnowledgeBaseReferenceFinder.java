package com.wenqu.ai.service.knowledge;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.KnowledgeBase;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.model.ModelReferenceScanner;

/**
 * 知识库上的模型引用扫描（向量模型/图谱模型列 + 检索/解析参数槽位）。
 */
@Component
@RequiredArgsConstructor
public class KnowledgeBaseReferenceFinder {

    /** 单类引用返回条数上限（防止一个供应商被几百个库引用时把响应撑爆；超出只给计数） */
    private static final int PER_KIND_MAX = 50;

    private final KnowledgeBaseMapper kbMapper;

    public List<ModelReferenceScanner.Reference> references(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>(kbReferences(prefix));
        out.addAll(kbParamReferences(prefix));
        return out;
    }

    /** 知识库：向量模型 + 图谱模型（引用的是向量模型，重建索引会连带全库不可检索） */
    List<ModelReferenceScanner.Reference> kbReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        for (KnowledgeBase kb : kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getDeleted, 0)
                .likeRight(KnowledgeBase::getEmbeddingRef, prefix))) {
            if (out.size() < PER_KIND_MAX) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_KB_EMBEDDING,
                        "知识库向量模型", kb.getName(), kb.getId(),
                        "该库向量检索会直接失败", true));
            }
        }
        List<KnowledgeBase> graphKb = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getDeleted, 0)
                .likeRight(KnowledgeBase::getGraphModelRef, prefix));
        for (KnowledgeBase kb : graphKb) {
            if (out.size() < PER_KIND_MAX) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_KB_GRAPH,
                        "知识库图谱模型", kb.getName(), kb.getId(),
                        "图谱增强抽取会失败", true));
            }
        }
        return out;
    }

    /**
     * 知识库的检索/解析参数里的模型（{@code query_params.rerank.model}、
     * {@code parse_params.visionRef}、{@code parse_params.ocrRef}）：这三槽不在独立列里，
     * 只能整列 like 粗筛再逐槽解析。**一个槽一条引用**——同一库把图片描述与 OCR 都绑到同一个
     * 供应商时那是两处要改，不是一处，且前端按 kind 决定「去修改」定位到哪个字段。
     * <p>重排模型失效是<b>静默降质</b>（退回融合分顺序，不报错），比直接失败更难归因，
     * 所以即使界面不会红着提醒用户，清单也必须报出来。
     */
    List<ModelReferenceScanner.Reference> kbParamReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        List<KnowledgeBase> kbs = kbMapper.selectList(new QueryWrapper<KnowledgeBase>()
                .eq("deleted", 0)
                .and(w -> w.like("query_params", jsonQuote(prefix)).or().like("parse_params", jsonQuote(prefix))));
        for (KnowledgeBase kb : kbs) {
            if (usesRef(jsonStr(kb.getQueryParams(), "rerank.model"), prefix)) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_KB_RERANK,
                        "知识库重排模型", kb.getName(), kb.getId(),
                        "该库精排会静默失效（退回融合分顺序，引用变多变杂但不报错）", true));
            }
            if (usesRef(jsonStr(kb.getParseParams(), "visionRef"), prefix)) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_KB_PARSE_VISION,
                        "知识库图片描述模型", kb.getName(), kb.getId(),
                        "解析时插图/截图转不成文字，图片内容进不了检索", true));
            }
            if (usesRef(jsonStr(kb.getParseParams(), "ocrRef"), prefix)) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_KB_PARSE_OCR,
                        "知识库扫描件 OCR 模型", kb.getName(), kb.getId(),
                        "扫描件/图片型 PDF 识别失败；留空会回落图片描述模型", true));
            }
        }
        return capPerKind(out, PER_KIND_MAX);
    }

    /**
     * 按 kind 各自截断到上限：同一库里绑到同一供应商的两个解析槽要各自计数，
     * 否则前 50 个库的图片描述模型会把后面所有库的 OCR 模型整类挤没（那一类就静默不报了）。
     */
    private static List<ModelReferenceScanner.Reference> capPerKind(
            List<ModelReferenceScanner.Reference> refs, int max) {
        Map<String, Integer> seen = new LinkedHashMap<>();
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        for (ModelReferenceScanner.Reference r : refs) {
            if (seen.merge(r.kind(), 1, Integer::sum) <= max){ out.add(r); }
        }
        return out;
    }

    /**
     * JSON 槽位粗筛用的串：{@code "providerId/}（带前引号）。
     * 独立列用 likeRight 锚住开头，JSON 里值在中间，只能整列 like；补上前引号才不会把
     * 恰好以该前缀开头的其它文本（如一段含斜杠的备注）也算成引用。
     */
    private static String jsonQuote(String prefix) {
        return "\"" + prefix;
    }

    /** JSON 文本里的一个字符串槽位（解析失败/缺失返回 null，与 KnowledgeBaseService 同口径） */
    private static String jsonStr(String json, String attr) {
        if (json == null || json.isBlank()){ return null; }
        try {
            com.alibaba.fastjson2.JSONObject o = com.alibaba.fastjson2.JSON.parseObject(json);
            return o == null ? null : o.getString(attr);
        } catch (Exception e) {
            return null;
        }
    }

    /** 粗筛命中后逐槽复核：值确实以 {@code providerId/} 开头才算引用 */
    private static boolean usesRef(String value, String prefix) {
        return value != null && value.startsWith(prefix);
    }
}
