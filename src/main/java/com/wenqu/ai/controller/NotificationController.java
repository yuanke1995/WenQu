package com.wenqu.ai.controller;

import com.wenqu.ai.dto.NotificationClearRequest;
import com.wenqu.ai.dto.NotificationIdsRequest;
import com.wenqu.ai.dto.NotificationPreferencesRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.notificationapi.NotificationWebService;
import com.wenqu.ai.vo.notify.NotificationCountsVo;
import com.wenqu.ai.vo.notify.NotificationDeletedVo;
import com.wenqu.ai.vo.notify.NotificationListVo;
import com.wenqu.ai.vo.notify.NotificationPreferencesSavedVo;
import com.wenqu.ai.vo.notify.NotificationPreferencesVo;
import com.wenqu.ai.vo.notify.NotificationUnreadVo;
import com.wenqu.ai.vo.notify.NotificationUpdatedVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站内通知接口（铃铛）：列表 / 未读数 / 已读。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.notificationapi.NotificationWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/notification")
@RequiredArgsConstructor
@Tag(name = "站内通知", description = "解析/工作流/网页源刷新等异步事件的通知：列表、未读数、标记已读")
public class NotificationController {

    private final NotificationWebService webService;

    @Operation(summary = "通知列表", description = "当前用户的通知（新→旧）；支持 type/types 类型筛选、q 关键词、unreadOnly 仅未读、cursor 游标分页。" +
            "返回 {items:[通知], nextCursor, hasMore, total, unreadCount}")
    @Permission("self:notification")
    @GetMapping("/list")
    public ResultJson<NotificationListVo> list(@RequestParam(value = "limit", defaultValue = "50") int limit,
                           @RequestParam(value = "type", required = false) String type,
                           @RequestParam(value = "types", required = false) String types,
                           @RequestParam(value = "q", required = false) String q,
                           @RequestParam(value = "unreadOnly", required = false) Boolean unreadOnly,
                           @RequestParam(value = "cursor", defaultValue = "0") long cursor) {
        return webService.list(limit, type, types, q, unreadOnly, cursor);
    }

    @Operation(summary = "未读数", description = "当前用户未读通知条数（铃铛 Badge 轮询用）")
    @Permission("self:notification")
    @GetMapping("/unread-count")
    public ResultJson<NotificationUnreadVo> unreadCount() {
        return webService.unreadCount();
    }

    @Operation(summary = "各类型未读计数", description = "返回 {counts:{类型:未读数}, unread:总未读}；通知中心筛选角标用")
    @Permission("self:notification")
    @GetMapping("/counts")
    public ResultJson<NotificationCountsVo> counts() {
        return webService.counts();
    }

    @Operation(summary = "标记已读", description = "body: {ids:[通知ID]}；只影响属于自己的未读通知")
    @Permission("self:notification")
    @PostMapping("/read")
    public ResultJson<NotificationUpdatedVo> markRead(@RequestBody NotificationIdsRequest body) {
        return webService.markRead(body);
    }

    @Operation(summary = "全部已读", description = "当前用户全部未读通知标记已读")
    @Permission("self:notification")
    @PostMapping("/read-all")
    public ResultJson<NotificationUpdatedVo> markAllRead() {
        return webService.markAllRead();
    }

    @Operation(summary = "标记未读", description = "body: {ids:[通知ID]}；只把属于自己的已读通知改回未读")
    @Permission("self:notification")
    @PostMapping("/unread")
    public ResultJson<NotificationUpdatedVo> markUnread(@RequestBody NotificationIdsRequest body) {
        return webService.markUnread(body);
    }

    @Operation(summary = "删除通知", description = "body: {ids:[通知ID]}；只删除属于自己的通知")
    @Permission("self:notification")
    @PostMapping("/delete")
    public ResultJson<NotificationDeletedVo> delete(@RequestBody NotificationIdsRequest body) {
        return webService.delete(body);
    }

    @Operation(summary = "清空通知", description = "body: {scope:'all'|'read'}；all=清空全部，read=仅清已读；都只清自己的")
    @Permission("self:notification")
    @PostMapping("/clear")
    public ResultJson<NotificationDeletedVo> clear(@RequestBody NotificationClearRequest body) {
        return webService.clear(body);
    }

    @Operation(summary = "通知类型偏好（静音 + 邮件提醒）",
            description = "返回本用户已静音的通知类型、已开启邮件提醒的类型，以及平台邮件通道是否开启")
    @Permission("self:notification")
    @GetMapping("/preferences")
    public ResultJson<NotificationPreferencesVo> getPreferences() {
        return webService.getPreferences();
    }

    @Operation(summary = "保存通知类型偏好（静音 + 邮件提醒）",
            description = "body: {mutedTypes:[类型常量...], mailTypes:[类型常量...]}；空数组=不静音/不收邮件")
    @Permission("self:notification")
    @PutMapping("/preferences")
    public ResultJson<NotificationPreferencesSavedVo> savePreferences(
            @RequestBody NotificationPreferencesRequest body) {
        return webService.savePreferences(body);
    }
}
