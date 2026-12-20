package com.wenqu.ai.service.scheduleapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ScheduledJobRequest;
import com.wenqu.ai.service.ScheduledJobService;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 定时任务接口编排：归属取当前登录人，BizException 统一转业务错误响应。 */
@Service
@RequiredArgsConstructor
public class ScheduledJobWebService {

    private final ScheduledJobService scheduledJobService;

    public ResultJson list(String projectId) {
        return ResultJson.ok(scheduledJobService.list(RequestUser.uid(), projectId));
    }

    public ResultJson overview() {
        return ResultJson.ok(scheduledJobService.overview(RequestUser.uid()));
    }

    public ResultJson preview(String cron, String timezone, int count) {
        try {
            return ResultJson.ok(scheduledJobService.preview(cron, timezone, count));
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson detail(String id) {
        try {
            return ResultJson.ok(scheduledJobService.detail(RequestUser.uid(), id));
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson create(ScheduledJobRequest body) {
        try {
            return ResultJson.ok(scheduledJobService.create(RequestUser.uid(),
                    body == null ? Map.of() : body.toMap()), "已创建");
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson update(String id, ScheduledJobRequest body) {
        try {
            return ResultJson.ok(scheduledJobService.update(RequestUser.uid(), id,
                    body == null ? Map.of() : body.toMap()), "已保存");
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson delete(String id) {
        try {
            scheduledJobService.delete(RequestUser.uid(), id);
            return ResultJson.ok(null, "已删除");
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson batchDelete(ScheduledJobRequest body) {
        Map<String, Object> values = body == null ? Map.of() : body.toMap();
        List<String> ids = BatchResults.parseIds(values);
        if (ids.isEmpty()) return ResultJson.error("请先选择要删除的任务");
        String uid = RequestUser.uid();
        List<String> succeeded = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (String id : ids) {
            String name = jobName(uid, id);
            try {
                scheduledJobService.delete(uid, id);
                succeeded.add(id);
            } catch (BizException e) {
                failed.add(BatchResults.failItem(id, name, e.getMessage()));
            }
        }
        return ResultJson.ok(BatchResults.result(ids, succeeded, failed));
    }

    public ResultJson batchEnabled(ScheduledJobRequest body) {
        Map<String, Object> values = body == null ? Map.of() : body.toMap();
        List<String> ids = BatchResults.parseIds(values);
        boolean enabled = body != null
                && Boolean.parseBoolean(String.valueOf(body.toMap().get("enabled")));
        if (ids.isEmpty()) return ResultJson.error("请先选择要操作的任务");
        String uid = RequestUser.uid();
        List<String> succeeded = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (String id : ids) {
            String name = jobName(uid, id);
            try {
                scheduledJobService.toggle(uid, id, enabled);
                succeeded.add(id);
            } catch (BizException e) {
                failed.add(BatchResults.failItem(id, name, e.getMessage()));
            }
        }
        return ResultJson.ok(BatchResults.result(ids, succeeded, failed));
    }

    public ResultJson restore(String id) {
        try {
            scheduledJobService.restore(RequestUser.uid(), id);
            return ResultJson.ok(null, "已撤销删除");
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson skipNext(String id) {
        try {
            return ResultJson.ok(scheduledJobService.skipNext(RequestUser.uid(), id), "已跳过下一次");
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson toggle(String id, ScheduledJobRequest body) {
        try {
            boolean enabled = body != null
                    && Boolean.parseBoolean(String.valueOf(body.toMap().get("enabled")));
            return ResultJson.ok(scheduledJobService.toggle(RequestUser.uid(), id, enabled),
                    enabled ? "已启用" : "已停用");
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson runNow(String id) {
        try {
            scheduledJobService.runNow(RequestUser.uid(), id);
            return ResultJson.ok(null, "已触发执行，稍后可在执行历史里查看结果");
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson runs(String id, int limit) {
        try {
            return ResultJson.ok(scheduledJobService.runs(RequestUser.uid(), id, limit));
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    private String jobName(String uid, String id) {
        try {
            Object d = scheduledJobService.detail(uid, id);
            Object name = d instanceof Map<?, ?> m ? m.get("name") : null;
            return name == null ? null : String.valueOf(name);
        } catch (Exception e) {
            return null;
        }
    }
}
