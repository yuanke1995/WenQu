package com.wenqu.ai.controller;

import com.wenqu.ai.config.EnterpriseOnly;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.TenantManageRequest;
import com.wenqu.ai.dto.TenantApplyRequest;
import com.wenqu.ai.dto.TenantApproveRequest;
import com.wenqu.ai.dto.TenantDeliverRequest;
import com.wenqu.ai.dto.TenantInviteCreateRequest;
import com.wenqu.ai.dto.TenantOpenInviteAcceptRequest;
import com.wenqu.ai.dto.TenantOpenInviteCreateRequest;
import com.wenqu.ai.dto.TenantRejectRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.tenant.TenantAdminService;
import com.wenqu.ai.service.tenant.TenantApplyFacade;
import com.wenqu.ai.service.tenant.TenantInviteFacade;
import com.wenqu.ai.service.tenant.TenantOpenInviteFacade;
import com.wenqu.ai.vo.tenant.TenantApplyResultVo;
import com.wenqu.ai.vo.tenant.TenantApproveResultVo;
import com.wenqu.ai.vo.tenant.TenantAutoApproveVo;
import com.wenqu.ai.vo.tenant.TenantAvailabilityVo;
import com.wenqu.ai.vo.tenant.TenantCreateVo;
import com.wenqu.ai.vo.tenant.TenantDeliverResultVo;
import com.wenqu.ai.vo.tenant.TenantDetailVo;
import com.wenqu.ai.vo.tenant.TenantInventoryVo;
import com.wenqu.ai.vo.tenant.TenantInviteLinkVo;
import com.wenqu.ai.vo.tenant.TenantInviteRowVo;
import com.wenqu.ai.vo.tenant.TenantMaterialVo;
import com.wenqu.ai.vo.tenant.TenantOnboardingVo;
import com.wenqu.ai.vo.tenant.TenantOpenInviteAcceptVo;
import com.wenqu.ai.vo.tenant.TenantOpenInvitePreviewVo;
import com.wenqu.ai.vo.tenant.TenantOpenInviteRowVo;
import com.wenqu.ai.vo.tenant.TenantOverviewVo;
import com.wenqu.ai.vo.tenant.TenantPendingCountVo;
import com.wenqu.ai.vo.tenant.TenantRequestRowVo;
import com.wenqu.ai.vo.tenant.TenantRequestStatusVo;
import com.wenqu.ai.vo.tenant.TenantResubmitPreviewVo;
import com.wenqu.ai.vo.tenant.TenantRowVo;
import com.wenqu.ai.vo.tenant.TenantUsageVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;


/**
 * 租户注册与成员归属：平台级开通/启停/归档/成员归属、租户级邀请与首登引导。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；管理/申请/邀请/自助逻辑在 service.tenant 下四个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/tenant")
@RequiredArgsConstructor
@Tag(name = "租户管理", description = "多租户：开通/启停租户、成员归属变更、租户落点清单（备份与恢复）")
public class TenantController {

    private final TenantAdminService adminService;
    private final TenantApplyFacade applyFacade;
    private final TenantOpenInviteFacade openInviteFacade;
    private final TenantInviteFacade inviteFacade;

    @Operation(summary = "租户清单（管理）",
            description = "每个租户的名称、启停状态与成员数（成员数跨租户统计，是平台视角）。"
                    + "平台级管理员看全量；租户级管理员只看自家一行——别家客户的存在与名字不外泄")
    @Permission("tenant:read")
    @GetMapping
    @EnterpriseOnly
    public ResultJson<List<TenantRowVo>> list(HttpServletRequest request) {
        return adminService.list(request);
    }

    @Operation(summary = "开通租户",
            description = "{\"id\":\"标识（小写字母数字-_，2-32 位，直接作为数据归属标识）\",\"name\":\"显示名\","



                                            + "\"contact\":\"联系人\",\"note\":\"备注\","
                                                    + "\"plan\":\"trial|standard|dedicated\","
                                                    + "\"domain\":\"company.com\"}。"
                    + "新租户初始为空：成员要从「成员管理」里把账号归属改过来")
    @Permission("tenant:manage")
    @PostMapping
    @EnterpriseOnly
    public ResultJson<TenantCreateVo> create(@RequestBody TenantManageRequest body,
                                                  HttpServletRequest request) {
        return adminService.create(body, request);
    }

    @Operation(summary = "启停租户",
            description = "{\"enabled\":true|false}。停用只挡该租户成员登录，数据一律保留；默认租户不能停用")
    @Permission("tenant:manage")
    @PostMapping("/{id}/status")
    @EnterpriseOnly
    public ResultJson<String> status(@PathVariable("id") String id, @RequestBody TenantManageRequest body,
                             HttpServletRequest request) {
        return adminService.status(id, body, request);
    }

    @Operation(summary = "变更成员归属",
            description = "{\"uid\":\"成员账号\",\"tenantId\":\"目标租户\"}。只改账号归属："
                    + "他已产出的会话、知识库、工作流留在原租户（要合并资源走显式的资源转移，不藏在改归属里）")
    @Permission("tenant:manage")
    @PostMapping("/member")
    @EnterpriseOnly
    public ResultJson<String> moveMember(@RequestBody TenantManageRequest body, HttpServletRequest request) {
        return adminService.moveMember(body, request);
    }

    @Operation(summary = "提交租户开通申请（免登录）",
            description = "公开入口：填机构名称、联系人、邮箱、用途、规模与可选材料。只落一条待审记录，"
                    + "开通由平台级管理员批准——自动放行等于把「谁能在这个平台上开客户」交给互联网。"
                    + "按 IP 限流，同机构/同邮箱有 pending 单时拒绝重复提交。")
    @PostMapping("/apply")
    public ResultJson<TenantApplyResultVo> apply(@RequestBody TenantApplyRequest body,
                                                 HttpServletRequest request) {
        return applyFacade.apply(body, request);
    }

    @Operation(summary = "工作区标识可用性（免登录）", description = "公开、按 IP 限流；只返回 available/reason/suggestions")
    @GetMapping("/availability")
    public ResultJson<TenantAvailabilityVo> availability(@RequestParam("desiredId") String desiredId,
                                                        HttpServletRequest request) {
        return applyFacade.availability(desiredId, request);
    }

    @Operation(summary = "申请进度查询（免登录）", description = "申请编号 + 提交邮箱双因子；不匹配时统一文案，避免枚举")
    @GetMapping("/requests/status")
    public ResultJson<TenantRequestStatusVo> requestStatus(@RequestParam("id") String id,
                                                         @RequestParam("email") String email,
                                                         HttpServletRequest request) {
        return applyFacade.requestStatus(id, email, request);
    }

    @Operation(summary = "驳回后重新申请预填（免登录）", description = "仅已驳回的申请；仍要重新提交，不自动复活")
    @GetMapping("/requests/resubmit")
    public ResultJson<TenantResubmitPreviewVo> resubmitPreview(@RequestParam("id") String id,
                                                           @RequestParam("email") String email,
                                                           HttpServletRequest request) {
        return applyFacade.resubmitPreview(id, email, request);
    }

    @Operation(summary = "待审申请数量", description = "侧栏角标用；管理员可读，非平台级返回 0")
    @Permission("tenant:read")
    @GetMapping("/requests/pending-count")
    @EnterpriseOnly
    public ResultJson<TenantPendingCountVo> pendingCount(HttpServletRequest request) {
        return applyFacade.pendingCount(request);
    }

    @Operation(summary = "重发凭据 / 重置首位管理员口令",
            description = "{\"resetPassword\":true|false}。明文口令不落库，reset=false 只重发提醒；"
                    + "reset=true 生成新口令、旧口令立即失效，并写入审计")
    @Permission("tenant:manage")
    @PostMapping("/requests/{id}/deliver")
    @EnterpriseOnly
    public ResultJson<TenantDeliverResultVo> deliver(@PathVariable("id") String id,
                                                   @RequestBody(required = false) TenantDeliverRequest body,
                                                   HttpServletRequest request) {
        return applyFacade.deliver(id, body, request);
    }

    @Operation(summary = "租户申请材料上传（免登录）", description = "PDF/PNG/JPG/WEBP，单份 ≤ 8MB；返回 {name,path,url,size}")
    @PostMapping(value = "/materials", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResultJson<TenantMaterialVo> uploadMaterial(@RequestParam("file") MultipartFile file,
                                                          HttpServletRequest request) {
        return applyFacade.uploadMaterial(file, request);
    }

    @Operation(summary = "平台租户概览", description = "租户总量 / 启停归档 / 待审 / 本月新增 / 最久等待")
    @Permission("tenant:read")
    @GetMapping("/overview")
    @EnterpriseOnly
    public ResultJson<TenantOverviewVo> overview(HttpServletRequest request) {
        return adminService.overview(request);
    }

    @Operation(summary = "租户详情", description = "注册信息 + 品牌 + 套餐 + 计数；平台级或本租户管理员")
    @Permission("tenant:read")
    @GetMapping("/{id}")
    @EnterpriseOnly
    public ResultJson<TenantDetailVo> detail(@PathVariable("id") String id, HttpServletRequest request) {
        return adminService.detail(id, request);
    }

    @Operation(summary = "租户用量", description = "成员/知识库/文档/会话/本月 tokens/套餐上限；平台级或本租户管理员")
    @Permission("tenant:read")
    @GetMapping("/{id}/usage")
    @EnterpriseOnly
    public ResultJson<TenantUsageVo> usage(@PathVariable("id") String id, HttpServletRequest request) {
        return adminService.usage(id, request);
    }

    @Operation(summary = "更新租户套餐与企业域名",
            description = "{\"plan\":\"trial|standard|dedicated\",\"domain\":\"company.com\"}；仅平台级")
    @Permission("tenant:manage")
    @PostMapping("/{id}/plan")
    @EnterpriseOnly
    public ResultJson<String> updatePlan(@PathVariable("id") String id, @RequestBody TenantManageRequest body,
                                 HttpServletRequest request) {
        return adminService.updatePlan(id, body, request);
    }

    @Operation(summary = "自动开通设置", description = "{\"enabled\":true,\"domains\":\"a.com,b.com\"}；仅平台级")
    @Permission("tenant:manage")
    @GetMapping("/auto-approve")
    @EnterpriseOnly
    public ResultJson<TenantAutoApproveVo> autoApprove(HttpServletRequest request) {
        return adminService.autoApprove(request);
    }

    @Operation(summary = "保存自动开通设置", description = "默认关闭；开启后命中域名白名单的申请会自动开通（口令邮件送达）")
    @Permission("tenant:manage")
    @PostMapping("/auto-approve")
    @EnterpriseOnly
    public ResultJson<TenantAutoApproveVo> saveAutoApprove(@RequestBody TenantManageRequest body,
        HttpServletRequest request) {
        return adminService.saveAutoApprove(body, request);
    }

    @Operation(summary = "开通申请清单", description = "status 留空=全部（待审优先由前端排）；仅平台级管理员可看")
    @Permission("tenant:read")
    @GetMapping("/requests")
    @EnterpriseOnly
    public ResultJson<List<TenantRequestRowVo>> requests(@RequestParam(value = "status",

            required = false) String status,
                                                          HttpServletRequest request) {
        return applyFacade.requests(status, request);
    }

    @Operation(summary = "批准开通申请",
            description = "开租户 + 建首位管理员账号（标识 <租户>-admin，随机口令只在这次结果里出现一次）。"
                    + "申请人没填期望标识时必须在这里给一个。")
    @Permission("tenant:manage")
    @PostMapping("/requests/{id}/approve")
    @EnterpriseOnly
    public ResultJson<TenantApproveResultVo> approveRequest(@PathVariable("id") String id,
                                                          @RequestBody(required = false) TenantApproveRequest body,
                                                          HttpServletRequest request) {
        return applyFacade.approveRequest(id, body, request);
    }

    @Operation(summary = "驳回开通申请", description = "驳回不动任何数据，只把这一单结掉并留说明")
    @Permission("tenant:manage")
    @PostMapping("/requests/{id}/reject")
    @EnterpriseOnly
    public ResultJson<TenantRequestRowVo> rejectRequest(@PathVariable("id") String id,
                                                         @RequestBody(required = false) TenantRejectRequest body,
                                                         HttpServletRequest request) {
        return applyFacade.rejectRequest(id, body, request);
    }

    @Operation(summary = "租户落点清单（备份与恢复用）",
            description = "该租户在库里与盘上的全部落点：成员、按租户归属的表与行数、磁盘目录（记忆/沙盒工作区/产物/附件/外溢原文/自装技能）、"
                    + "Redis 键形态，以及不随租户走的全局部分。备份脚本按这份清单取数，路径规则不在脚本里重抄一遍。仅平台级可用。")
    @Permission("tenant:read")
    @GetMapping("/{id}/inventory")
    @EnterpriseOnly
    public ResultJson<TenantInventoryVo> inventory(@PathVariable("id") String id, HttpServletRequest request) {
        return adminService.inventory(id, request);
    }

    @Operation(summary = "归档租户", description = "归档=只读：成员不可登录、数据保留、可导出、可恢复；默认租户不能归档")
    @Permission("tenant:manage")
    @PostMapping("/{id}/archive")
    @EnterpriseOnly
    public ResultJson<String> archive(@PathVariable("id") String id, HttpServletRequest request) {
        return adminService.archive(id, request);
    }

    @Operation(summary = "恢复归档租户", description = "恢复为启用状态；成员即可重新登录")
    @Permission("tenant:manage")
    @PostMapping("/{id}/restore")
    @EnterpriseOnly
    public ResultJson<String> restore(@PathVariable("id") String id, HttpServletRequest request) {
        return adminService.restore(id, request);
    }

    @Operation(summary = "更新租户品牌",
            description = "{\"brandName\":\"\",\"brandLogo\":\"\",\"brandColor\":\"\",\"loginHint\":\"\"}；空串=恢复默认。"
                    + "平台级可改任意租户（需 tenant:manage）；租户管理员凭 tenant:read 只能改自己这一家")
    @Permission("tenant:read")
    @PostMapping("/{id}/brand")
    @EnterpriseOnly
    public ResultJson<String> updateBrand(@PathVariable("id") String id, @RequestBody TenantManageRequest body,
                                  HttpServletRequest request) {
        return adminService.updateBrand(id, body, request);
    }

    @Operation(summary = "生成开通邀请", description = "平台预批准；返回 path=/open/{token}，明文 token 仅此一次")
    @Permission("tenant:manage")
    @PostMapping("/open-invites")
    @EnterpriseOnly
    public ResultJson<TenantInviteLinkVo> createOpenInvite(
            @RequestBody(required = false) TenantOpenInviteCreateRequest body,
            HttpServletRequest request) {
        return openInviteFacade.create(body, request);
    }

    @Operation(summary = "开通邀请清单", description = "不返回 token 明文；状态按有效期/次数实时折算")
    @Permission("tenant:read")
    @GetMapping("/open-invites")
    @EnterpriseOnly
    public ResultJson<List<TenantOpenInviteRowVo>> openInvites(HttpServletRequest request) {
        return openInviteFacade.list(request);
    }

    @Operation(summary = "撤销开通邀请")
    @Permission("tenant:manage")
    @PostMapping("/open-invites/{id}/revoke")
    @EnterpriseOnly
    public ResultJson<String> revokeOpenInvite(@PathVariable("id") String id, HttpServletRequest request) {
        return openInviteFacade.revoke(id, request);
    }

    @Operation(summary = "开通邀请预览（免登录）", description = "只回预填信息，不回 token 或其它邀请")
    @GetMapping("/open-invites/preview")
    public ResultJson<TenantOpenInvitePreviewVo> previewOpenInvite(@RequestParam("token") String token,
                                                             HttpServletRequest request) {
        return openInviteFacade.preview(token, request);
    }

    @Operation(summary = "接受开通邀请（免登录）", description = "建租户 + 首位管理员（密码由客户自设）并发送凭据")
    @PostMapping("/open-invites/accept")
    public ResultJson<TenantOpenInviteAcceptVo> acceptOpenInvite(@RequestBody TenantOpenInviteAcceptRequest body,
                                                            HttpServletRequest request) {
        return openInviteFacade.accept(body, request);
    }

    @Operation(summary = "生成租户邀请",
            description = "{\"roleIds\":\"成员,知识库管理员\",\"deptId\":\"\",\"email\":\"\",\"maxUses\":1,\"expireDays\":7}；"
                    + "返回 path=/join/{token}，明文 token 仅此一次")
    @Permission("tenant:manage")
    @PostMapping("/invites")
    public ResultJson<TenantInviteLinkVo> createInvite(
            @RequestBody(required = false) TenantInviteCreateRequest body) {
        return inviteFacade.createInvite(body);
    }

    @Operation(summary = "本租户在途邀请", description = "不返回 token 明文；过期/用尽在 status 里如实呈现")
    @Permission("tenant:read")
    @GetMapping("/invites")
    public ResultJson<List<TenantInviteRowVo>> invites() {
        return inviteFacade.invites();
    }

    @Operation(summary = "撤销邀请", description = "已用尽的链接也能撤销（仅挡未来的使用）")
    @Permission("tenant:manage")
    @PostMapping("/invites/{id}/revoke")
    public ResultJson<String> revokeInvite(@PathVariable("id") String id) {
        inviteFacade.revokeInvite(id);
        return ResultJson.ok("已撤销");
    }

    @Operation(summary = "新租户首登引导状态",
            description = "五项状态按真实数据计算：改密（审计）/ 建部门 / 邀请成员 / 绑定模型 / 建知识库。单租户部署 required=false")
    @Permission("self:preference")
    @GetMapping("/onboarding")
    public ResultJson<TenantOnboardingVo> onboarding() {
        return inviteFacade.onboarding();
    }
}
