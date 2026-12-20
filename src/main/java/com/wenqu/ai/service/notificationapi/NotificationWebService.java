package com.wenqu.ai.service.notificationapi;

import com.wenqu.ai.dto.NotificationClearRequest;
import com.wenqu.ai.dto.NotificationIdsRequest;
import com.wenqu.ai.dto.NotificationPreferencesRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.MailDispatchService;
import com.wenqu.ai.service.NotificationService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.notify.NotificationCountsVo;
import com.wenqu.ai.vo.notify.NotificationDeletedVo;
import com.wenqu.ai.vo.notify.NotificationListVo;
import com.wenqu.ai.vo.notify.NotificationPreferencesSavedVo;
import com.wenqu.ai.vo.notify.NotificationPreferencesVo;
import com.wenqu.ai.vo.notify.NotificationUnreadVo;
import com.wenqu.ai.vo.notify.NotificationUpdatedVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 站内通知与通知偏好编排。 */
@Service
@RequiredArgsConstructor
public class NotificationWebService {

    private final NotificationService notificationService;
    private final MailDispatchService mailDispatch;
    private final UserMapper userMapper;

    public ResultJson<NotificationListVo> list(int limit, String type, String types, String q,
                                               Boolean unreadOnly, long cursor) {
        return ResultJson.ok(notificationService.list(RequestUser.uid(), limit, type,
                parseTypes(types), unreadOnly, parseKeyword(q), cursor));
    }

    public ResultJson<NotificationUnreadVo> unreadCount() {
        return ResultJson.ok(new NotificationUnreadVo(notificationService.unreadCount(RequestUser.uid())));
    }

    public ResultJson<NotificationCountsVo> counts() {
        return ResultJson.ok(new NotificationCountsVo(
                notificationService.countsByType(RequestUser.uid()),
                notificationService.unreadCount(RequestUser.uid())));
    }

    public ResultJson<NotificationUpdatedVo> markRead(NotificationIdsRequest body) {
        List<String> ids = idsOf(body == null ? null : body.getIds());
        return ResultJson.ok(new NotificationUpdatedVo(notificationService.markRead(RequestUser.uid(), ids)));
    }

    public ResultJson<NotificationUpdatedVo> markAllRead() {
        return ResultJson.ok(new NotificationUpdatedVo(notificationService.markAllRead(RequestUser.uid())));
    }

    public ResultJson<NotificationUpdatedVo> markUnread(NotificationIdsRequest body) {
        List<String> ids = idsOf(body == null ? null : body.getIds());
        return ResultJson.ok(new NotificationUpdatedVo(notificationService.markUnread(RequestUser.uid(), ids)));
    }

    public ResultJson<NotificationDeletedVo> delete(NotificationIdsRequest body) {
        List<String> ids = idsOf(body == null ? null : body.getIds());
        return ResultJson.ok(new NotificationDeletedVo(notificationService.delete(RequestUser.uid(), ids)));
    }

    public ResultJson<NotificationDeletedVo> clear(NotificationClearRequest body) {
        String scope = body == null ? "all" : body.effectiveScope();
        return ResultJson.ok(new NotificationDeletedVo(notificationService.clear(RequestUser.uid(), scope)));
    }

    public ResultJson<NotificationPreferencesVo> getPreferences() {
        User u = userMapper.selectById(RequestUser.uid());
        return ResultJson.ok(new NotificationPreferencesVo(
                notificationService.getMutedTypes(RequestUser.uid()),
                mailDispatch.getSelfMailTypes(RequestUser.uid()),
                mailDispatch.enabled(),
                u == null || u.getEmail() == null ? "" : u.getEmail()));
    }

    public ResultJson<NotificationPreferencesSavedVo> savePreferences(NotificationPreferencesRequest body) {
        List<String> muted = idsOf(body == null ? null : body.getMutedTypes());
        notificationService.setMutedTypes(RequestUser.uid(), muted);
        List<String> mail = idsOf(body == null ? null : body.getMailTypes());
        mailDispatch.setSelfMailTypes(RequestUser.uid(), mail);
        return ResultJson.ok(new NotificationPreferencesSavedVo(
                notificationService.getMutedTypes(RequestUser.uid()),
                mailDispatch.getSelfMailTypes(RequestUser.uid())));
    }

    private static List<String> idsOf(Object raw) {
        return raw instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
    }

    private static String parseKeyword(String raw) {
        if (raw == null) return null;
        String v = raw.trim();
        if (v.isEmpty()) return null;
        return v.length() > 60 ? v.substring(0, 60) : v;
    }

    private static List<String> parseTypes(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(","))
                .map(String::trim).filter(t -> !t.isBlank()).distinct().limit(30).toList();
    }
}
