package com.wenqu.ai.controller;

import com.wenqu.ai.dto.OpsAnnouncementRequest;
import com.wenqu.ai.dto.OpsBatchLogoutRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.opsapi.OpsAnnouncementWebService;
import com.wenqu.ai.service.opsapi.OpsMonitorWebService;
import com.wenqu.ai.vo.ops.AnnouncementVo;
import com.wenqu.ai.vo.ops.OpsBatchForceLogoutVo;
import com.wenqu.ai.vo.ops.OpsCheckupHistoryRowVo;
import com.wenqu.ai.vo.ops.OpsCheckupReportVo;
import com.wenqu.ai.vo.ops.OpsCheckupTrendPointVo;
import com.wenqu.ai.vo.ops.OpsPresenceVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 运维保障与治理（管理员面）：系统巡检 / 会话治理 / 平台公告。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；监控与公告逻辑在 service.opsapi 下服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/ops")
@RequiredArgsConstructor
@Tag(name = "运维保障", description = "系统巡检 / 会话治理（强制下线）/ 平台公告")
public class OpsController {

    private final OpsMonitorWebService monitorService;
    private final OpsAnnouncementWebService announcementService;

    @Operation(summary = "立即巡检", description = "MySQL/Redis/关键词引擎/落盘磁盘/审计链/供应商/登录安全态势 "
            + "逐项体检，overall 取最差项；报告落库并入审计，历史可回看")
    @Permission("ops:manage")
    @PostMapping("/checkup")
    public ResultJson<OpsCheckupReportVo> runCheckup(HttpServletRequest request) {
        return monitorService.runCheckup(request);
    }

    @Operation(summary = "最近一次巡检报告", description = "优先读库：后端重启后仍能回看上一条；未巡检过返回 null")
    @Permission("ops:read")
    @GetMapping("/checkup/last")
    public ResultJson<OpsCheckupReportVo> lastCheckup(HttpServletRequest request) {
        return monitorService.lastCheckup(request);
    }

    @Operation(summary = "巡检历史", description = "最近 N 天的报告摘要（不含逐项 checks），按时间倒序")
    @Permission("ops:read")
    @GetMapping("/checkup/history")
    public ResultJson<List<OpsCheckupHistoryRowVo>> checkupHistory(
            @RequestParam(value = "days", defaultValue = "7") int days,
            @RequestParam(value = "limit", defaultValue = "20") int limit,
            HttpServletRequest request) {
        return monitorService.checkupHistory(days, limit, request);
    }

    @Operation(summary = "巡检趋势", description = "按天聚合：每天跑了几次、失败/留意几次、平均耗时与最差结论")
    @Permission("ops:read")
    @GetMapping("/checkup/trend")
    public ResultJson<List<OpsCheckupTrendPointVo>> checkupTrend(
            @RequestParam(value = "days", defaultValue = "7") int days,
            HttpServletRequest request) {
        return monitorService.checkupTrend(days, request);
    }

    @Operation(summary = "单次巡检详情", description = "含逐项 checks：查什么、当前值、处置建议与耗时")
    @Permission("ops:read")
    @GetMapping("/checkup/{id}")
    public ResultJson<OpsCheckupReportVo> checkupDetail(@PathVariable("id") String id, HttpServletRequest request) {
        return monitorService.checkupDetail(id, request);
    }

    @Operation(summary = "强制下线", description = "该账号已签发的全部令牌（所有设备）当场失效：会话代数 +1。"
            + "适用：账号疑似被盗、离职即踢。本人改密/管理员重置密码会自动做同一件事")
    @Permission("ops:manage")
    @PostMapping("/user/{uid}/force-logout")
    public ResultJson<String> forceLogout(@PathVariable("uid") String uid, HttpServletRequest request) {
        return monitorService.forceLogout(uid, request);
    }

    @Operation(summary = "批量强制下线", description = "body {uids:[...]}，单次最多 100 个账号；逐个落审计，返回成功/失败计数")
    @Permission("ops:manage")
    @PostMapping("/user/batch-force-logout")
    public ResultJson<OpsBatchForceLogoutVo> batchForceLogout(@RequestBody OpsBatchLogoutRequest body,
                                                            HttpServletRequest request) {
        return monitorService.batchForceLogout(body, request);
    }

    @Operation(summary = "在线快照", description = "uids=逗号分隔（当页成员，可空）。返回 {windowHours, count, users:{uid:最后活跃ISO}}。"
            + "在线口径：最近 24 小时内有带令牌请求；平台管理员看全局，租户管理员看本租户。Redis 读取失败时 count=null")
    @Permission("ops:read")
    @GetMapping("/presence")
    public ResultJson<OpsPresenceVo> presence(@RequestParam(value = "uids", required = false) String uids,
                                                    HttpServletRequest request) {
        return monitorService.presence(uids, request);
    }

    @Operation(summary = "公告管理清单", description = "含下线的（历史可查）；平台级管理员看全部租户，租户管理员看本租户")
    @Permission("ops:read")
    @GetMapping("/announcement")
    public ResultJson<List<AnnouncementVo>> listAnnouncements(HttpServletRequest request) {
        return announcementService.listAnnouncements(request);
    }

    @Operation(summary = "发布/更新公告", description = "level: info=通知 warn=警示 danger=紧急。"
            + "tenantId 仅平台级管理员可指定（跨租户发布）；租户管理员固定发本租户")
    @Permission("ops:manage")
    @PostMapping("/announcement")
    public ResultJson<AnnouncementVo> saveAnnouncement(@RequestBody OpsAnnouncementRequest body,
                                                     HttpServletRequest request) {
        return announcementService.saveAnnouncement(body, request);
    }

    @Operation(summary = "下线公告", description = "保留行不真删——发出去让全员看见的事要有痕迹，误下线可恢复；要彻底清除走删除端点")
    @Permission("ops:manage")
    @DeleteMapping("/announcement/{id}")
    public ResultJson<String> deleteAnnouncement(@PathVariable("id") String id, HttpServletRequest request) {
        return announcementService.deleteAnnouncement(id, request);
    }

    @Operation(summary = "删除公告", description = "物理删除，仅已下线的公告可删（发布中的先下线再删）；删除动作带标题入审计")
    @Permission("ops:manage")
    @DeleteMapping("/announcement/{id}/purge")
    public ResultJson<String> purgeAnnouncement(@PathVariable("id") String id, HttpServletRequest request) {
        return announcementService.purgeAnnouncement(id, request);
    }

    @Operation(summary = "当前生效公告（登录用户）", description = "本租户发布中、在时间窗口内、命中当前用户部门/角色的公告；"
            + "登录后横幅数据源；任何登录用户可读，read 标记表示当前用户是否已读过")
    @Permission("announcement:self")
    @GetMapping("/announcement/active")
    public ResultJson<List<AnnouncementVo>> activeAnnouncements() {
        return announcementService.activeAnnouncements();
    }

    @Operation(summary = "标记公告已读", description = "横幅关闭或展开详情时调用；幂等，同一公告同一人只记一次。"
            + "任何登录用户都可标记自己的已读，不需要 ops 权限")
    @Permission("announcement:self")
    @PostMapping("/announcement/{id}/read")
    public ResultJson<String> markAnnouncementRead(@PathVariable("id") String id) {
        return announcementService.markAnnouncementRead(id);
    }
}
