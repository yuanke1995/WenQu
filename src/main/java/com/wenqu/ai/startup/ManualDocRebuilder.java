package com.wenqu.ai.startup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Chunk;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.parser.TextParser;
import com.wenqu.ai.service.document.DocumentService;
import lombok.extern.slf4j.Slf4j;

/**
 * 官方内置手册单篇重建：删旧 → 建新 → 分块 → 逐块向量化与关键词索引。
 */
@Slf4j
class ManualDocRebuilder {

    private final DocumentService documentService;
    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final TextParser textParser;

    ManualDocRebuilder(DocumentService documentService, AiDocumentMapper documentMapper,
                       KnowledgeMapper knowledgeMapper, TextParser textParser) {
        this.documentService = documentService;
        this.documentMapper = documentMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.textParser = textParser;
    }

    /**
     * 重建单篇：彻底清除旧文档（向量/知识块/关键词索引/版本快照）→ 建新文档 → 分块 → 逐块向量化+关键词索引。
     * 旧手册篇目属于系统同步产物，不进入任何人的回收站，因此这里走物理清除而不是软删。
     *
     * @return true=成功（文档 status=0 且指纹已落）；false=失败（文档 status=3、指纹留空 → 下次启动自愈重建）
     */
    boolean rebuildDoc(KnowledgeBase kb, ManualSeedService.ManualFile mf, AiDocument old) {
        try {
            if (old != null) {
                documentService.purge(old.getId());
            }
        } catch (Exception e) {
            // 旧文档向量删除失败：保留旧行下次重试（不产生"MySQL 已删、向量残留"孤儿）
            log.error("[ManualSeed] 篇目 {} 旧文档清理失败，本轮跳过: {}", mf.fileName(), e.getMessage());
            return false;
        }
        AiDocument doc = createPendingDoc(kb, mf);
        try {
            processDoc(doc, mf);
        } catch (Exception e) {
            doc.setStatus(3);
            doc.setFailReason("手册解析失败: " + truncate(e.getMessage()));
            doc.setParseDesc("内置手册同步失败");
            log.error("[ManualSeed] 篇目 {} 解析失败: {}", mf.fileName(), e.getMessage(), e);
        }
        doc.setUpdateTime(LocalDateTime.now());
        documentMapper.updateById(doc);
        return doc.getStatus() != null && doc.getStatus() == 0;
    }

    private AiDocument createPendingDoc(KnowledgeBase kb, ManualSeedService.ManualFile mf) {
        AiDocument doc = new AiDocument();
        doc.setFileName(mf.fileName());
        doc.setFileType("md");
        doc.setFileSize((long) mf.bytes().length);
        doc.setStatus(2);
        doc.setParseProgress(0);
        doc.setParseDesc("内置手册同步中");
        doc.setDescription(ManualSeedService.MANUAL_DOC_DESC);
        doc.setKbId(kb.getId());
        doc.setCreatedBy("system");
        doc.setDeleted(0);
        doc.setVersion(0);
        LocalDateTime now = LocalDateTime.now();
        doc.setCreateTime(now);
        doc.setUpdateTime(now);
        documentMapper.insert(doc);
        return doc;
    }

    private void processDoc(AiDocument doc, ManualSeedService.ManualFile mf) throws Exception {
        Path tmp = Files.createTempFile("wenqu-manual-", ".md");
        try {
            Files.write(tmp, mf.bytes());
            List<Chunk> chunks = textParser.parse(tmp, mf.fileName(), doc.getId());
            if (chunks.isEmpty()) {
                throw new IllegalStateException("手册文件未解析出任何内容");
            }
            int embedFailed = embedChunks(doc, chunks);
            applyChunkOutcome(doc, mf, chunks.size(), embedFailed);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private int embedChunks(AiDocument doc, List<Chunk> chunks) {
        LocalDateTime now = doc.getCreateTime();
        int embedFailed = 0;
        for (int i = 0; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            Knowledge k = new Knowledge();
            k.setDocId(doc.getId());
            k.setTitle(c.title());
            k.setContent(c.content());
            k.setTitlePath(c.titlePath());
            k.setImages(c.images().isEmpty() ? null : JSON.toJSONString(c.images()));
            k.setChunkIndex(i);
            k.setStatus(0);
            k.setContentHash(documentService.contentHash(c.title(), c.titlePath(), c.content(), c.images()));
            k.setCreateTime(now);
            knowledgeMapper.insert(k);
            // 单块向量化+关键词索引（与「手动新增知识块」同口径）；失败计数不中断——
            // 只要有一块失败，整篇置失败状态（半成品篇目不进检索：检索只取 status=0）
            if (!documentService.embedAndStore(k, c.content())) {
                embedFailed++;
            }
        }
        return embedFailed;
    }

    private void applyChunkOutcome(AiDocument doc, ManualSeedService.ManualFile mf, int total, int embedFailed) {
        doc.setChunkCount(total);
        if (embedFailed > 0) {
            doc.setStatus(3);
            doc.setFailReason("向量化失败（" + embedFailed + "/" + total + " 块未同步）：向量模型不可用或调用失败；修复后重启服务自动重建");
            doc.setParseDesc("内置手册同步失败");
            log.error("[ManualSeed] 篇目 {} 向量化失败 {}/{} 块，已置失败状态（重启自愈）",
                    mf.fileName(), embedFailed, total);
        } else {
            doc.setStatus(0);
            doc.setFailReason(null);
            doc.setParseProgress(100);
            doc.setParseDesc("内置手册同步完成（" + total + " 块）");
            doc.setVersion(1);
            doc.setSourceHash(mf.sha256());
            log.info("[ManualSeed] 篇目同步完成: {}（{} 块）", mf.fileName(), total);
        }
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() > 400 ? s.substring(0, 400) : s;
    }
}
