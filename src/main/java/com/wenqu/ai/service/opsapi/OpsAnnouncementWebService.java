package com.wenqu.ai.service.opsapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.OpsAnnouncementRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Announcement;
import com.wenqu.ai.service.org.AnnouncementService;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.ops.AnnouncementVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 平台公告管理与当前用户公告读取。 */
@Service
@RequiredArgsConstructor
public class OpsAnnouncementWebService {
    private final AdminGuard adminGuard;
    private final AnnouncementService announcementService;

    public ResultJson<List<AnnouncementVo>> listAnnouncements(HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:read")) {
            return ResultJson.error("公告管理仅管理员可查看");
        }
        return ResultJson.ok(TenantContext.asPlatformIfSuper(announcementService::adminList)
                .stream().map(AnnouncementVo::from).toList());
    }

    public ResultJson<AnnouncementVo> saveAnnouncement(OpsAnnouncementRequest body, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:manage")) {
            return ResultJson.error("公告管理仅管理员可操作");
        }
        OpsAnnouncementRequest req = body == null ? new OpsAnnouncementRequest() : body;
        Announcement a = buildAnnouncement(req);
        return ResultJson.ok(AnnouncementVo.from(TenantContext.asPlatformIfSuper(() ->
                announcementService.save(a, str(req.getTenantId())))));
    }

    private static Announcement buildAnnouncement(OpsAnnouncementRequest body) {
        Announcement a = new Announcement();
        a.setId(str(body.getId()));
        a.setTitle(str(body.getTitle()));
        a.setContent(str(body.getContent()));
        a.setContentFormat(str(body.getContentFormat()));
        a.setLevel(str(body.getLevel()));
        a.setAudienceType(str(body.getAudienceType()));
        a.setAudienceIds(audienceIds(body.getAudienceIds()));
        a.setStartTime(time(body.getStartTime()));
        a.setEndTime(time(body.getEndTime()));
        Object enabled = body.getEnabled();
        a.setEnabled(enabled == null ? 1 : Integer.parseInt(String.valueOf(enabled)));
        return a;
    }

    private static String audienceIds(Object ids) {
        if (!(ids instanceof List<?> list)) {
            return str(ids);
        }
        List<String> parts = new ArrayList<>();
        for (Object o : list) {
            if (o != null && !String.valueOf(o).isBlank()) {
                parts.add(String.valueOf(o).trim());
            }
        }
        return parts.isEmpty() ? null : String.join(",", parts);
    }

    public ResultJson<String> deleteAnnouncement(String id, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:manage")) {
            return ResultJson.error("公告管理仅管理员可操作");
        }
        TenantContext.asPlatformIfSuper(() -> announcementService.disable(id));
        return ResultJson.ok("已下线");
    }

    public ResultJson<String> purgeAnnouncement(String id, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:manage")) {
            return ResultJson.error("公告管理仅管理员可操作");
        }
        TenantContext.asPlatformIfSuper(() -> announcementService.purge(id));
        return ResultJson.ok("已删除");
    }

    public ResultJson<List<AnnouncementVo>> activeAnnouncements() {
        return ResultJson.ok(announcementService.active().stream().map(AnnouncementVo::from).toList());
    }

    public ResultJson<String> markAnnouncementRead(String id) {
        announcementService.markRead(id);
        return ResultJson.ok("已读");
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static LocalDateTime time(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        if (s.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (Exception ignored) {
            try {
                return LocalDate.parse(s).atStartOfDay();
            } catch (Exception e) {
                throw new BizException("时间格式应为 yyyy-MM-ddTHH:mm:ss 或 yyyy-MM-dd");
            }
        }
    }
}
