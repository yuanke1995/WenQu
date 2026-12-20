package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.RetrievalDebugRequestBody;
import com.wenqu.ai.service.RetrievalFilter;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 检索调试入参解析：DTO → 内部上下文请求（question 校验兜底、kbIds 归一、filter 转换）。
 *
 * @author yuanke
 */
@Component
public class RetrievalDebugRequestParser {

    /** 解析请求 DTO；question 为空兜底抛业务错误（主校验由 DTO @NotBlank 完成）。 */
    public RetrievalDebugRequest parse(RetrievalDebugRequestBody body) {
        String question = body.getQuestion();
        if (question == null || question.isBlank()) {
            throw new BizException("请输入问题");
        }
        Collection<String> kbIds = null;
        if (body.getKbIds() != null && !body.getKbIds().isEmpty()) {
            kbIds = body.getKbIds().stream().filter(s -> s != null && !s.isBlank()).toList();
        }
        RetrievalFilter filter = parseFilter(body.getFilter());
        return new RetrievalDebugRequest(question, kbIds, filter, body.isFilterPresent(),
                text(body.getAgentId()), text(body.getSessionId()), text(body.getModelRef()));
    }

    /**
     * 调试用元数据过滤：键缺省=不限；显式空数组=无结果（与生产 RetrievalFilter 同一语义）。
     */
    private static RetrievalFilter parseFilter(RetrievalDebugRequestBody.Filter filter) {
        if (filter == null) {
            return RetrievalFilter.NONE;
        }
        Set<String> docIds = strings(filter.getDocIds());
        if (docIds != null && docIds.size() > 500) {
            throw new BizException("filter.docIds 调试上限 500 条");
        }
        Integer days = filter.getUpdatedWithinDays();
        return new RetrievalFilter(
                strings(filter.getKbIds()),
                docIds,
                strings(filter.getTags()),
                strings(filter.getFileTypes()),
                days == null || days <= 0 ? null : LocalDateTime.now().minusDays(days),
                null,
                text(filter.getCreatedBy()));
    }

    /** 缺省 → null（不限）；出现但为空列表 → 空集合（无结果）。 */
    private static Set<String> strings(List<String> list) {
        if (list == null) {
            return null;
        }
        Set<String> out = new LinkedHashSet<>();
        for (String v : list) {
            if (v == null) {
                continue;
            }
            String s = v.trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static String text(String v) {
        if (v == null) {
            return null;
        }
        String s = v.trim();
        return s.isEmpty() ? null : s;
    }
}
