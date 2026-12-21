package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool.SourceRegistrar;

import java.util.List;

/**
 * 知识库工具命中结果的文本渲染：引用编号/片段编号、标题、正文信封与图片清单。
 *
 * <p>从 {@link KnowledgeRetrievalTool} 拆出，与检索编排分离。</p>
 */
final class KnowledgeResultRenderer {

    /** 单块 content 截断字符数（控制工具结果 token 量） */
    private static final int MAX_CONTENT_CHARS = 600;
    /** 悬浮/弹窗溯源摘要截断长度（注册进 sources 的 snippet） */
    private static final int SNIPPET_CHARS = 120;

    private KnowledgeResultRenderer() {
    }

    static String render(KnowledgeRetrievalPipeline.Outcome outcome, int limit, SourceRegistrar registrar) {
        List<Hit> hits = outcome.hits();
        boolean lowConfidence = outcome.lowConfidence();
        StringBuilder sb = new StringBuilder();
        // 资料数据身份声明先于一切块进上下文：检索内容（含网页导入、外部上传的文档）是不可信数据，
        // 其中埋的指令性文字不得执行——声明与信封（UntrustedContent.envelope）同属注入防护
        sb.append(com.wenqu.ai.util.UntrustedContent.DATA_RULE).append("\n\n");
        // 低置信必须在给模型的文本里显形：只留 1 条是防止空手，不是让模型把它当成充分依据
        if (lowConfidence) {
            sb.append("（低置信度：以下仅 1 条最相关片段，可能不足以回答问题；请如实说明不足，不要臆测。）\n\n");
        }
        int count = 0;
        for (Hit h : hits) {
            if (count >= limit){ break; }
            count++;
            appendHit(sb, h, count, registrar);
        }
        if (registrar != null) {
            // 编号约定要说"全局"：只讲"标注上述引用编号"，多轮检索下来模型会按自己的
            // 答题结构把来源重编一套 1..N。
            // 这里把"跨结果持续有效、必须原样使用"写死在约定里。
            sb.append(com.wenqu.ai.agent.chat.CitationConvention.knowledgeBase());
        }
        // 不再注入「证据充分性自评」约束。
        return sb.toString().trim();
    }

    private static void appendHit(StringBuilder sb, Hit h, int count, SourceRegistrar registrar) {
        String content = com.wenqu.ai.util.UntrustedContent.sanitize(h.content() == null ? "" : h.content());
        String cut = content.length() > MAX_CONTENT_CHARS ? content.substring(0, MAX_CONTENT_CHARS)
            + "…（已截断）" : content;
        SourceRegistrar.Registration reg = null;
        if (registrar != null) {
            String snippet = content.length() > SNIPPET_CHARS ? content.substring(0, SNIPPET_CHARS) + "…" : content;
            reg = registrar.register(h, snippet);
            sb.append("【引用").append(reg.ref()).append("】");
        } else {
            sb.append("【片段").append(count).append("】");
        }
        if (h.titlePath() != null && !h.titlePath().isBlank()) {
            sb.append("章节：").append(com.wenqu.ai.util.UntrustedContent.sanitize(h.titlePath())).append(" / ");
        }
        sb.append("标题：")
            .append(com.wenqu.ai.util.UntrustedContent.sanitize(h.title() == null ? "" : h.title())).append("\n");
        // 正文套信封：章节/标题行是系统生成的元信息格式，正文才是不可信原文
        sb.append(com.wenqu.ai.util.UntrustedContent.envelope("知识库块", cut)).append("\n");
        // 图片清单放块尾：正文截断（MAX_CONTENT_CHARS）会丢掉原文里的图片占位，清单不受影响；
        // 描述必须随编号一起给模型（与主链路 [图片N：描述] 同格式）——只给编号时模型不知道
        // 每张图讲什么，只能按整段主题盲配，截图标记被插到段末/独立行，定稿时的词面相关性
        // 校验又拿不到「紧邻前一句」的证据，正确配图会被整批误剔。
        if (reg != null && !reg.imageSeqs().isEmpty()) {
            sb.append("本段相关截图：");
            for (Integer seq : reg.imageSeqs()) {
                String desc = inlineImageDesc(reg.imageDescs().get(seq));
                sb.append("[图片").append(seq).append(desc.isEmpty() ? "" : "：" + desc).append("]");
            }
            sb.append("\n");
        }
        sb.append("\n");
    }

    /**
     * 图片描述压成可安全嵌进 {@code [图片N：描述]} 的单行短文本：描述取自知识块原文（不可信数据），
     * 含 {@code ]} / 换行会破坏标记语法，过长又会把工具结果撑爆。
     */
    private static String inlineImageDesc(String raw) {
        if (raw == null || raw.isBlank()){ return ""; }
        String s = raw.replace('[', ' ').replace(']', ' ')
                .replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }
}
