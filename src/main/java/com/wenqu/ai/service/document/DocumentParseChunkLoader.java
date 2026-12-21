package com.wenqu.ai.service.document;

import com.wenqu.ai.common.ParseFatalException;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Chunk;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.parser.DocumentParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 解析前段：读取文档、应用库级解析参数、解析分块并做截断保护。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseChunkLoader {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final DocumentParseState parseState;
    private final ConfigService configService;
    private final AppProperties properties;
    private final DocumentParseParamsSupport paramsSupport;

    AiDocument loadDoc(String docId) {
        return documentMapper.selectById(docId);
    }

    Parsed parseChunks(String docId, AiDocument doc, String fileName, Path source, DocumentParser parser)
            throws Exception {
        // 解析参数按知识库解析：全局设置（chunk.*）为底 ← 本库 parse_params 覆盖，线程局部生效——
        // 解析器/processUpload 里的 configService 读取自动取到本库值；视觉模型同理（图片描述按库 visionRef）。
        // 仅对本次解析生效，finally 清除；解析参数改动只影响之后的解析（历史文档需重解析）。
        KnowledgeBase parseKb =
                doc.getKbId() == null || doc.getKbId().isBlank() ? null : kbMapper.selectById(doc.getKbId());
        paramsSupport.applyParseParams(parseKb, doc);
        parseState.update(docId, 5, "开始解析");
        // 流式解析：直接传源文件 Path（已持久落盘），避免大文件全量读入堆内存
        parseState.update(docId, 10, "解析文档内容(图片较多时较慢)");
        List<Chunk> chunks = parser.parse(source, fileName, docId,
                (percent, desc) -> parseState.update(docId, percent, desc));
        // 分块重叠：不再改写块正文（content 保持净内容），重叠尾巴作为 embedding 文本前缀在循环内计算——
        // 不入库、不进指纹，因此邻块变动不会连锁改变本块指纹（chunk.overlap 可调，0=关闭）
        int overlap = configService.getInt("chunk.overlap", properties.getChunk().getOverlap());
        // 截断保护：超大文档只保留前 maxChunks 块（防止 embedding 调用数万次/解析失控）
        int maxChunks = configService.getInt(ConfigKeys.CHUNK_MAX_CHUNKS, ConfigDefaults.CHUNK_MAX_CHUNKS);
        String ft = doc.getFileType() == null ? "" : doc.getFileType().toLowerCase();
        boolean table = "xlsx".equals(ft) || "csv".equals(ft);
        // 表格按行成块，100+ 行很常见：给表格一个更高地板，避免被全局 maxChunks 截在前面几行
        if (table) {
            maxChunks = Math.max(maxChunks, 5000);
        }
        int truncatedChunks = 0;
        if (maxChunks > 0 && chunks.size() > maxChunks) {
            // fail-loud：截断不再静默——计数入终态 desc（"截断保留前N/共M块"）
            truncatedChunks = chunks.size() - maxChunks;
            log.warn("[{}] 文档过大，解析出 {} 块，按配置截断保留前 {} 块（丢弃 {} 块）",
                    docId, chunks.size(), maxChunks, truncatedChunks);
            chunks = new ArrayList<>(chunks.subList(0, maxChunks));
        }
        if (chunks.isEmpty()) {
            // 终态错误：重试多少次都还是空，交给队列直接置 dead，别白耗一轮退避
            throw new ParseFatalException("文档未解析出任何内容");
        }
        return new Parsed(chunks, truncatedChunks, overlap);
    }

    record Parsed(List<Chunk> chunks, int truncatedChunks, int overlap) {
    }
}
