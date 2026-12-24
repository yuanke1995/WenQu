package com.wenqu.ai.controller;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SessionArchivePurgeRequest;
import com.wenqu.ai.service.session.SessionArchiveService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionArchiveCountVo;
import com.wenqu.ai.vo.session.SessionArchivePageVo;
import com.wenqu.ai.vo.session.SessionArchivePurgeVo;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 会话归档：归档/恢复、归档列表、永久删除（个人设置「归档管理」页与侧栏右键「归档」的支撑面）。 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "会话归档", description = "归档/恢复、归档列表、永久删除")
public class SessionArchiveController {

    private final SessionArchiveService archiveService;

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/archive")
    public ResultJson<String> archive(@PathVariable("sessionId") String sessionId) {
        archiveService.archive(RequestUser.uid(), sessionId);
        return ResultJson.ok("操作成功");
    }

    @Permission("session:write")
    @PutMapping("/session/{sessionId}/unarchive")
    public ResultJson<String> unarchive(@PathVariable("sessionId") String sessionId) {
        archiveService.unarchive(RequestUser.uid(), sessionId);
        return ResultJson.ok("操作成功");
    }

    @Permission("session:read")
    @GetMapping("/session-archives")
    public ResultJson<SessionArchivePageVo> listArchived(
            @Parameter(description = "标题模糊搜索（可选）")
            @RequestParam(value = "keyword", required = false) String keyword,
            @Parameter(description = "分页偏移（首页不传；后续页传上一页返回的 nextCursor）")
            @RequestParam(value = "cursor", required = false) Integer cursor,
            @Parameter(description = "每页条数（默认 20，上限 100）")
            @RequestParam(value = "size", required = false, defaultValue = "20") int size) {
        return ResultJson.ok(archiveService.listArchived(RequestUser.uid(), keyword, cursor, size));
    }

    @Permission("session:read")
    @GetMapping("/session-archives/count")
    public ResultJson<SessionArchiveCountVo> countArchived() {
        return ResultJson.ok(new SessionArchiveCountVo(archiveService.countArchived(RequestUser.uid())));
    }

    @Permission("session:delete")
    @PostMapping("/session-archives/purge")
    public ResultJson<SessionArchivePurgeVo> purge(@RequestBody SessionArchivePurgeRequest body) {
        int deleted = body != null && Boolean.TRUE.equals(body.getAll())
                ? archiveService.purgeAll(RequestUser.uid())
                : archiveService.purge(RequestUser.uid(), body == null ? List.of() : body.getIds());
        return ResultJson.ok(new SessionArchivePurgeVo(deleted));
    }

    @Permission("session:delete")
    @DeleteMapping("/session/{sessionId}/purge")
    public ResultJson<String> purgeOne(@PathVariable("sessionId") String sessionId) {
        archiveService.purge(RequestUser.uid(), List.of(sessionId));
        return ResultJson.ok("操作成功");
    }
}
