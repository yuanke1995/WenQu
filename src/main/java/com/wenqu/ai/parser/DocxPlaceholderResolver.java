package com.wenqu.ai.parser;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Docx 图片占位符回填协作者：把正文里的 [图片] 占位按序替换为 [图片：描述]（join 并发描述结果）。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
final class DocxPlaceholderResolver {

    private static final Logger LOG = LoggerFactory.getLogger(DocxParser.class);

    private DocxPlaceholderResolver() {
    }

    /** [图片] 占位按序替换为 [图片：描述]（join 并发描述结果） */
    static String resolve(String rawContent, List<DocxSavedImage> currentImages) {
        if (currentImages.isEmpty()){ return rawContent; }
        StringBuilder out = new StringBuilder();
        Matcher m = Pattern.compile("\\[图片]").matcher(rawContent);
        int imgIdx = 0;
        while (m.find() && imgIdx < currentImages.size()) {
            DocxSavedImage img = currentImages.get(imgIdx++);
            String desc = img.descFuture().join();
            // desc 可能为 null：队列满降级（completedFuture(null)）或视觉模型调用失败返回 null，均按"无描述"处理
            m.appendReplacement(out, desc == null || desc.isBlank()
                    ? "[图片]"
                    : "[图片：" + Matcher.quoteReplacement(sanitizeDesc(desc)) + "]");
        }
        m.appendTail(out);
        if (imgIdx != currentImages.size()) {
            LOG.warn("图片占位与图片数不一致: 占位{} 图片{}", imgIdx, currentImages.size());
        }
        return out.toString();
    }

    /**
     * 描述文本写入 [图片：…] 标记前的方括号清理：下游多处按"标记内不含 ]"正则解析
     * （CitationConvention.IMG_NUMBER_PATTERN、DocumentService IMG_PH/重叠尾巴、
     * QaLogService、历史剥离与前端 markdown 渲染），描述含 ASCII [] 会让标记被截断错配，统一换全角。
     */
    static String sanitizeDesc(String desc) {
        if (desc == null || desc.isEmpty()){ return desc; }
        return desc.replace("[", "［").replace("]", "］");
    }
}
