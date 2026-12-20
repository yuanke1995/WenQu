package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wenqu.ai.mapper.ScheduleRunLogMapper;
import com.wenqu.ai.model.ScheduleRunLog;
import com.wenqu.ai.vo.schedule.ScheduleRunLogVo;
import com.wenqu.ai.vo.schedule.ScheduleRunsClearedVo;
import com.wenqu.ai.vo.schedule.ScheduleRunsPageVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 定时任务执行日志查询（设置页「定时任务」面板）。
 * <p>
 * 写入方是 {@link com.wenqu.ai.schedule.ScheduleCenter}（只记有信息量的执行：失败/手动触发/有产出，
 * 高频扫描任务空跑不落行），
 * 本服务只做分页查询与面向界面的行裁剪——任务列表快照/手动触发直接走 ScheduleCenter，
 * 不经过本服务（避免多一层转发）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ScheduleAdminService {

    private final ScheduleRunLogMapper scheduleRunLogMapper;

    /**
     * 执行日志分页。
     *
     * @param taskName 任务名精确筛选（null/all = 全部）
     * @param success  1=成功 0=失败（null = 全部）
     */
    public ScheduleRunsPageVo listRuns(String taskName, Integer success, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(10, size), 100);
        LambdaQueryWrapper<ScheduleRunLog> qw = new LambdaQueryWrapper<>();
        if (taskName != null && !taskName.isBlank() && !"all".equals(taskName)) {
            qw.eq(ScheduleRunLog::getTaskName, taskName);
        }
        if (success != null) {
            qw.eq(ScheduleRunLog::getSuccess, success);
        }
        qw.orderByDesc(ScheduleRunLog::getStartedAt);
        Page<ScheduleRunLog> pg = scheduleRunLogMapper.selectPage(new Page<>(p, s), qw);
        List<ScheduleRunLogVo> rows = new ArrayList<>();
        for (ScheduleRunLog r : pg.getRecords()) {
            rows.add(new ScheduleRunLogVo(r.getId(), r.getTaskName(), r.getTriggerType(), r.getSuccess(),
                    r.getErrorMsg(), r.getDurationMs(), r.getStartedAt(), r.getFinishedAt()));
        }
        return new ScheduleRunsPageVo(rows, pg.getTotal(), p, s);
    }

    /**
     * 清空全部执行日志（立即生效，不等保留期清理任务）。空跑不记后写入量已收敛，
     * 但失败与有效执行仍会长期累积，界面提供一键清空；返回删除行数供提示。
     */
    public ScheduleRunsClearedVo clearRuns() {
        return new ScheduleRunsClearedVo(scheduleRunLogMapper.delete(null));
    }
}
