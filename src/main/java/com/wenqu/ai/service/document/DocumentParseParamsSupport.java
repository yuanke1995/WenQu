package com.wenqu.ai.service.document;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import com.wenqu.ai.service.agents.VisionService;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 文档解析参数：知识库级覆盖与默认值展示。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseParamsSupport {

    private final ConfigService configService;
    private final AppProperties properties;
    private final VisionService visionService;

    /**
     * 应用知识库级解析参数：parse_params JSON 的白名单键（chunk.*）以线程局部覆盖生效，
     * 视觉模型交给 VisionService 的解析期双槽位（图片描述按库路由；扫描件 OCR 可单独指定）；
     * 未配置的键继承全局。
     * 文档级覆盖：上传时为本文档指定的视觉模型（doc.visionRef）优先——对该文档**所有**图片理解
     * （内嵌图描述与扫描页 OCR）生效；留空 = 双槽位各按库配置。
     */
    void applyParseParams(KnowledgeBase kb, AiDocument doc) {
        if (kb == null) {
            return;
        }
        String raw = kb.getParseParams();
        if (raw != null && !raw.isBlank()) {
            try {
                JSONObject p = JSON.parseObject(raw);
                if (p != null) {
                    Map<String, String> overrides = new LinkedHashMap<>();
                    for (String key : DocumentService.PARSE_PARAM_KEYS) {
                        Object v = p.get(key);
                        if (v != null && !String.valueOf(v).isBlank()) {
                            overrides.put(key, String.valueOf(v).trim());
                        }
                    }
                    if (!overrides.isEmpty()) {
                        configService.putOverrides(overrides);
                        log.info("[{}] 应用知识库「{}」解析参数覆盖: {}", kb.getId(), kb.getName(), overrides.keySet());
                    }
                }
            } catch (Exception e) {
                log.warn("[{}] 知识库「{}」解析参数解析失败（忽略，使用全局设置）: {}",
                        kb.getId(), kb.getName(), e.getMessage());
            }
        }
        String visionRef = parseVisionRef(kb);
        String ocrRef = parseOcrRef(kb);
        String docRef = doc == null || doc.getVisionRef() == null ? "" : doc.getVisionRef().trim();
        if (!docRef.isBlank()) {
            // 文档级覆盖（上传时指定）：本文档所有图片理解都用它，优先于库级双槽位
            visionService.startParseScope(docRef, docRef);
        } else {
            visionService.startParseScope(visionRef, ocrRef);
        }
    }

    /**
     * 解析参数内置默认（知识库弹窗占位符 + 新建库预填的唯一展示源）。
     * <p>全局默认值层已退役（2026-11-14，系统设置不再有「文档解析默认模板」）：
     * 默认值=yml 层 AppProperties（解析读点的 fallback 同源）+ ConfigDefaults 常量，留空=跟随这里的值。
     */
    Map<String, String> parseParamDefaults() {
        AppProperties.Chunk c = properties.getChunk();
        Map<String, String> m = new LinkedHashMap<>();
        m.put("chunk.maxSize", String.valueOf(c.getMaxSize()));
        m.put("chunk.overlap", String.valueOf(c.getOverlap()));
        m.put("chunk.maxChunks", String.valueOf(ConfigDefaults.CHUNK_MAX_CHUNKS));
        m.put("chunk.maxImages", String.valueOf(ConfigDefaults.CHUNK_MAX_IMAGES));
        m.put("chunk.structural", String.valueOf(c.isStructural()));
        m.put("chunk.structuralRatio", String.valueOf(c.getStructuralRatio()));
        m.put("chunk.headingDepth", String.valueOf(c.getHeadingDepth()));
        m.put("parse.qaEnabled", "true");
        m.put("parse.qaPerChunk", "2");
        m.put("parse.childEnabled", "true");
        m.put("parse.childSize", String.valueOf(ConfigDefaults.PARSE_CHILD_SIZE));
        m.put("parse.ocrEngine", "none");
        m.put("parse.ocrMinText", String.valueOf(ConfigDefaults.PARSE_OCR_MIN_TEXT));
        m.put("parse.ocrDpi", String.valueOf(ConfigDefaults.PARSE_OCR_DPI));
        return m;
    }

    /** 知识库 parse_params 里的 visionRef（空=解析时跳过图片描述） */
    String parseVisionRef(KnowledgeBase kb) {
        return parseParamRef(kb, "visionRef");
    }

    /** 知识库 parse_params 里的 ocrRef（扫描件 OCR 模型；空=回落 visionRef，跟随语义） */
    String parseOcrRef(KnowledgeBase kb) {
        return parseParamRef(kb, "ocrRef");
    }

    /** parse_params JSON 取引用键（空/解析失败返回 ""） */
    String parseParamRef(KnowledgeBase kb, String key) {
        String raw = kb.getParseParams();
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            JSONObject p = JSON.parseObject(raw);
            Object v = p == null ? null : p.get(key);
            return v == null ? "" : String.valueOf(v).trim();
        } catch (Exception e) {
            return "";
        }
    }
}
