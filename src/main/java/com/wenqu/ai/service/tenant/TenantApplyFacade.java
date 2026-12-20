package com.wenqu.ai.service.tenant;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.TenantApplyRequest;
import com.wenqu.ai.dto.TenantApproveRequest;
import com.wenqu.ai.dto.TenantDeliverRequest;
import com.wenqu.ai.dto.TenantRejectRequest;
import com.wenqu.ai.service.RateLimitService;
import com.wenqu.ai.service.TenantMaterialService;
import com.wenqu.ai.service.TenantRequestService;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * 租户开通申请链路：公开申请/进度/重提预填、平台待审数/清单/批准/驳回/送达、申请材料上传。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class TenantApplyFacade {

    private final TenantAccessGuard guard;
    private final TenantRequestService requestService;
    private final TenantMaterialService materialService;
    private final RateLimitService rateLimitService;

    public ResultJson<Map<String, Object>> apply(TenantApplyRequest body, HttpServletRequest request) {
        return ResultJson.ok(requestService.apply(
                attr(body == null ? null : body.getOrgName()),
                attr(body == null ? null : body.getDesiredId()),
                attr(body == null ? null : body.getContactName()),
                attr(body == null ? null : body.getContactEmail()),
                attr(body == null ? null : body.getPurpose()),
                attr(body == null ? null : body.getScale()),
                attr(body == null ? null : body.getDomain()),
                body == null ? null : body.getSsoRequested(),
                attr(body == null ? null : body.getMaterials()),
                attr(body == null ? null : body.getResubmitOf()),
                guard.clientIp(request)), "申请已提交，请等平台处理");
    }

    public ResultJson<Map<String, Object>> availability(String desiredId, HttpServletRequest request) {
        return ResultJson.ok(requestService.availability(desiredId, guard.clientIp(request)));
    }

    public ResultJson<Map<String, Object>> requestStatus(String id, String email, HttpServletRequest request) {
        return ResultJson.ok(requestService.publicStatus(id, email, guard.clientIp(request)));
    }

    public ResultJson<Map<String, Object>> resubmitPreview(String id, String email, HttpServletRequest request) {
        return ResultJson.ok(requestService.resubmitPreview(id, email, guard.clientIp(request)));
    }

    public ResultJson<Map<String, Object>> pendingCount(HttpServletRequest request) {
        if (!guard.hasPermission(request, "tenant:read")) {
            return ResultJson.error("无权限");
        }
        long n = guard.isSuperadmin() ? requestService.pendingCount() : 0;
        return ResultJson.ok(Map.of("count", n));
    }

    public ResultJson<Map<String, Object>> deliver(String id, TenantDeliverRequest body, HttpServletRequest request) {
        guard.requireSuper(request);
        boolean reset = body != null && Boolean.TRUE.equals(body.getResetPassword());
        return ResultJson.ok(requestService.deliver(id, reset), "已处理");
    }

    public ResultJson<Map<String, Object>> uploadMaterial(MultipartFile file, HttpServletRequest request) {
        rateLimitService.checkRateLimit("apply-material", "ip:" + guard.clientIp(request));
        return ResultJson.ok(materialService.save(file));
    }

    public ResultJson<List<Map<String, Object>>> requests(String status, HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(requestService.list(status));
    }

    public ResultJson<Map<String, Object>> approveRequest(String id, TenantApproveRequest body,
                                                         HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(requestService.approve(id, RequestUser.uid(),
                body == null ? null : body.getTenantId()), "已开通");
    }

    public ResultJson<Map<String, Object>> rejectRequest(String id, TenantRejectRequest body,
                                                        HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(requestService.reject(id, RequestUser.uid(),
                body == null ? null : body.getNote()), "已驳回");
    }

    private static String attr(String value) {
        return value;
    }
}
