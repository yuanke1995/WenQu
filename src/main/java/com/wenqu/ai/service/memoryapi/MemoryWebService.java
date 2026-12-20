package com.wenqu.ai.service.memoryapi;

import com.wenqu.ai.dto.MemorySaveRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.memory.MemoryService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.memory.MemoryFileVo;
import com.wenqu.ai.vo.memory.MemoryOverviewVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 个人长期记忆面板编排。 */
@Service
@RequiredArgsConstructor
public class MemoryWebService {

    private final MemoryService memoryService;

    public ResultJson<MemoryOverviewVo> overview(String agentId) {
        return ResultJson.ok(memoryService.overview(RequestUser.uid(), agentId));
    }

    public ResultJson<MemoryFileVo> content(String path, String agentId) {
        return ResultJson.ok(memoryService.content(RequestUser.uid(), agentId, path));
    }

    public ResultJson<MemoryOverviewVo> save(MemorySaveRequest body, String agentId) {
        return ResultJson.ok(memoryService.saveMemoryMd(RequestUser.uid(), agentId,
                body == null ? null : body.getContent()), "已保存");
    }

    public ResultJson<MemoryOverviewVo> compact(String agentId) {
        return ResultJson.ok(memoryService.compact(RequestUser.uid(), agentId), "已裁剪");
    }

    public ResultJson<MemoryOverviewVo> clear(String agentId) {
        return ResultJson.ok(memoryService.clearAll(RequestUser.uid(), agentId), "已清空");
    }

    public ResultJson<MemoryOverviewVo> deleteDaily(String date, String agentId) {
        return ResultJson.ok(memoryService.deleteDaily(RequestUser.uid(), agentId, date), "已删除");
    }
}
