package com.wenqu.ai.service.opsapi;

import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.OpsBatchLogoutRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.auth.AuthService;
import com.wenqu.ai.service.chat.OnlinePresenceService;
import com.wenqu.ai.service.ops.OpsCheckupService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.ops.OpsBatchForceLogoutVo;
import com.wenqu.ai.vo.ops.OpsCheckupHistoryRowVo;
import com.wenqu.ai.vo.ops.OpsCheckupReportVo;
import com.wenqu.ai.vo.ops.OpsCheckupTrendPointVo;
import com.wenqu.ai.vo.ops.OpsPresenceVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/** 运维监控：巡检、强制下线与在线快照。 */
@Service
@RequiredArgsConstructor
public class OpsMonitorWebService {
    private final OpsCheckupService checkupService;
    private final AuthService authService;
    private final AdminGuard adminGuard;
    private final OnlinePresenceService presenceService;

    public ResultJson<OpsCheckupReportVo> runCheckup(HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:manage")) {
            return ResultJson.error("系统巡检仅管理员可执行");
        }
        return ResultJson.ok(checkupService.run("manual"));
    }

    public ResultJson<OpsCheckupReportVo> lastCheckup(HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:read")) {
            return ResultJson.error("系统巡检仅管理员可查看");
        }
        return ResultJson.ok(checkupService.last());
    }

    public ResultJson<List<OpsCheckupHistoryRowVo>> checkupHistory(int days, int limit, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:read")) {
            return ResultJson.error("系统巡检仅管理员可查看");
        }
        return ResultJson.ok(checkupService.history(days, limit));
    }

    public ResultJson<List<OpsCheckupTrendPointVo>> checkupTrend(int days, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:read")) {
            return ResultJson.error("系统巡检仅管理员可查看");
        }
        return ResultJson.ok(checkupService.trend(days));
    }

    public ResultJson<OpsCheckupReportVo> checkupDetail(String id, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:read")) {
            return ResultJson.error("系统巡检仅管理员可查看");
        }
        return ResultJson.ok(checkupService.detail(id));
    }

    public ResultJson<String> forceLogout(String uid, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:manage")) {
            return ResultJson.error("强制下线仅管理员可操作");
        }
        authService.forceLogout(uid);
        return ResultJson.ok("已强制下线");
    }

    public ResultJson<OpsBatchForceLogoutVo> batchForceLogout(OpsBatchLogoutRequest body, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:manage")) {
            return ResultJson.error("批量强制下线仅管理员可操作");
        }
        Object raw = body == null ? null : body.getUids();
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return ResultJson.error("uids 必须是非空数组");
        }
        List<String> uids = normalizeUids(list);
        if (uids.size() > 100) {
            return ResultJson.error("单次最多 100 个账号（当前 " + uids.size() + " 个）");
        }
        List<String> errors = new ArrayList<>();
        int ok = logoutEach(uids, errors);
        return ResultJson.ok(new OpsBatchForceLogoutVo(ok, errors.size(), errors), "已强制下线 " + ok + " 个账号"
                + (errors.isEmpty() ? "" : "，失败 " + errors.size() + " 个"));
    }

    private static List<String> normalizeUids(List<?> list) {
        List<String> uids = new ArrayList<>();
        for (Object o : list) {
            String uid = o == null ? null : String.valueOf(o).trim();
            if (uid != null && !uid.isBlank() && !uids.contains(uid)) {
                uids.add(uid);
            }
        }
        return uids;
    }

    private int logoutEach(List<String> uids, List<String> errors) {
        int ok = 0;
        for (String uid : uids) {
            try {
                authService.forceLogout(uid);
                ok++;
            } catch (Exception e) {
                errors.add(uid + "：" + e.getMessage());
            }
        }
        return ok;
    }

    public ResultJson<OpsPresenceVo> presence(String uids, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "ops:read")) {
            return ResultJson.error("在线数据仅管理员可查看");
        }
        List<String> uidsWanted = new ArrayList<>();
        if (uids != null && !uids.isBlank()) {
            for (String s : uids.split(",")) {
                String uid = s.trim();
                if (!uid.isEmpty() && uidsWanted.size() < 500) {
                    uidsWanted.add(uid);
                }
            }
        }
        return ResultJson.ok(presenceService.snapshot(RequestUser.superadmin(),
                TenantContext.current(), uidsWanted));
    }
}
