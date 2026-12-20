package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.RetrievalFilter;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索调试入参解析：question 必填校验、kbIds 范围列表、元数据 filter 与可选 session/agent/model 字段。
 *
 * @author yuanke
 */
@Component
public class RetrievalDebugRequestParser {

    /** 解析请求体；question 为空立即抛业务错误（与原提示一致）。 */
    public RetrievalDebugRequest parse(Map<String, Object> body) {
        Object q = body.get("question");
        String question = q == null ? "" : String.valueOf(q);
        if (question.isBlank()) {
            throw new BizException("请输入问题");
        }
        Collection<String> kbIds = null;
        if (body.get("kbIds") instanceof List<?> l && !l.isEmpty()) {
            kbIds = l.stream().map(String::valueOf).filter(s -> !s.isBlank()).toList();
        }
        RetrievalFilter filter = parseFilter(body);
        return new RetrievalDebugRequest(question, kbIds, filter, body.containsKey("filter"),
                text(body.get("agentId")), text(body.get("sessionId")), text(body.get("modelRef")));
    }

    /**
     * 调试用元数据过滤：body.filter = {kbIds, docIds, tags, fileTypes, updatedWithinDays, createdBy}。
     * 键缺省=不限；显式空数组=无结果（与生产 RetrievalFilter 同一语义）。
     */
    private static RetrievalFilter parseFilter(Map<String, Object> body) {
        if (!(body.get("filter") instanceof Map<?, ?> raw)) {
            return RetrievalFilter.NONE;
        }
        Integer days = intValue(raw.get("updatedWithinDays"));
        Set<String> docIds = strings(raw.get("docIds"));
        if (docIds != null && docIds.size() > 500) {
            throw new BizException("filter.docIds 调试上限 500 条");
        }
        return new RetrievalFilter(
                strings(raw.get("kbIds")),
                docIds,
                strings(raw.get("tags")),
                strings(raw.get("fileTypes")),
                days == null || days <= 0 ? null : LocalDateTime.now().minusDays(days),
                null,
                text(raw.get("createdBy")));
    }

    /** 缺省 → null（不限）；出现但为空数组 → 空集合（无结果）。 */
    private static Set<String> strings(Object v) {
        if (v == null) {
            return null;
        }
        if (!(v instanceof List<?> list)) {
            return null;
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object o : list) {
            if (o == null) {
                continue;
            }
            String s = String.valueOf(o).trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static Integer intValue(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String text(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }
}
