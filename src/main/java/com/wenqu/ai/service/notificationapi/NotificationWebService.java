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

    public ResultJson list(int limit, String type, String types, String q,
                           Boolean unreadOnly, long cursor) {
        return ResultJson.ok(notificationService.list(RequestUser.uid(), limit, type,
                parseTypes(types), unreadOnly, parseKeyword(q), cursor));
    }

    public ResultJson unreadCount() {
        return ResultJson.ok(Map.of("count", notificationService.unreadCount(RequestUser.uid())));
    }

    public ResultJson counts() {
        Map<String, Long> counts = notificationService.countsByType(RequestUser.uid());
        return ResultJson.ok(Map.of("counts", counts, "unread", notificationService.unreadCount(RequestUser.uid())));
    }

    public ResultJson markRead(NotificationIdsRequest body) {
        List<String> ids = idsOf(body == null ? null : body.getIds());
        return ResultJson.ok(Map.of("updated", notificationService.markRead(RequestUser.uid(), ids)));
    }

    public ResultJson markAllRead() {
        return ResultJson.ok(Map.of("updated", notificationService.markAllRead(RequestUser.uid())));
    }

    public ResultJson markUnread(NotificationIdsRequest body) {
        List<String> ids = idsOf(body == null ? null : body.getIds());
        return ResultJson.ok(Map.of("updated", notificationService.markUnread(RequestUser.uid(), ids)));
    }

    public ResultJson delete(NotificationIdsRequest body) {
        List<String> ids = idsOf(body == null ? null : body.getIds());
        return ResultJson.ok(Map.of("deleted", notificationService.delete(RequestUser.uid(), ids)));
    }

    public ResultJson clear(NotificationClearRequest body) {
        String scope = body == null ? "all" : body.effectiveScope();
        return ResultJson.ok(Map.of("deleted", notificationService.clear(RequestUser.uid(), scope)));
    }

    public ResultJson getPreferences() {
        User u = userMapper.selectById(RequestUser.uid());
        return ResultJson.ok(Map.of(
                "mutedTypes", notificationService.getMutedTypes(RequestUser.uid()),
                "mailTypes", mailDispatch.getSelfMailTypes(RequestUser.uid()),
                "mailEnabled", mailDispatch.enabled(),
                "email", u == null || u.getEmail() == null ? "" : u.getEmail()));
    }

    public ResultJson savePreferences(NotificationPreferencesRequest body) {
        List<String> muted = idsOf(body == null ? null : body.getMutedTypes());
        notificationService.setMutedTypes(RequestUser.uid(), muted);
        List<String> mail = idsOf(body == null ? null : body.getMailTypes());
        mailDispatch.setSelfMailTypes(RequestUser.uid(), mail);
        return ResultJson.ok(Map.of(
                "mutedTypes", notificationService.getMutedTypes(RequestUser.uid()),
                "mailTypes", mailDispatch.getSelfMailTypes(RequestUser.uid())));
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
