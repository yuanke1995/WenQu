package com.wenqu.ai.service.quota;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.vo.quota.QuotaWaitingRunVo;
import lombok.RequiredArgsConstructor;

/** 当前挂起中的 Run 列表（按等待时长倒序，用于识别长期挂起）。 */
@Service
@RequiredArgsConstructor
public class QuotaWaitingRunService {

    private final RunMapper runMapper;
    private final QuotaSubjectLabelService labelService;

    public List<QuotaWaitingRunVo> waitingRuns() {
        List<QuotaWaitingRunVo> out = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> row : runMapper.listWaitingRuns()) {
            LocalDateTime since = localDateTime(row.get("waitingSince"));
            long minutes = since == null ? 0L : Math.max(0L, Duration.between(since, now).toMinutes());
            String type = str(row.get("principalType"));
            String id = str(row.get("principalId"));
            QuotaSubjectLabelService.SubjectLabel label = labelService.resolve(type, id);
            out.add(new QuotaWaitingRunVo(str(row.get("runId")), type, id,
                    label == null ? null : label.name(),
                    str(row.get("sessionId")), str(row.get("waitingKind")),
                    since == null ? null : since.toString(), minutes));
        }
        return out;
    }

    private static LocalDateTime localDateTime(Object o) {
        if (o instanceof LocalDateTime v) {
            return v;
        }
        if (o instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        String s = str(o);
        if (s.isEmpty()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
