package com.wenqu.ai.controller;

import com.wenqu.ai.config.EnterpriseOnly;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.auditapi.AuditWebService;
import com.wenqu.ai.vo.audit.AuditPageVo;
import com.wenqu.ai.vo.audit.AuditVerifyVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

/**
 * 统一审计事件的查询、导出与链校验。
 * <p>本类只做 HTTP 路由；权限守卫、跨租户判定与 CSV 导出编排在 service.auditapi.AuditWebService。
 *
 * @author yuanke
 */
@EnterpriseOnly
@RestController
@RequestMapping("/api/ai/audit")
@RequiredArgsConstructor
@Tag(name = "审计事件", description = "统一审计事件查询、合规导出与哈希链校验")
public class AuditController {

    private final AuditWebService webService;

    @Operation(summary = "审计事件查询",
            description = "按时间/操作人/动作/关键字分页查（时间倒序）。默认只看得到<b>本租户</b>的事件；"
                    + "平台级（superadmin）可带 tenant=某租户 跨租户审阅。actions 给下拉选项，"
                    + "droppedSinceStart=本进程因队列满未入库的条数（非 0 说明审计有缺口，日志里仍有全文）")
    @Permission("audit:read")
    @GetMapping
    public ResultJson<AuditPageVo> list(@RequestParam(value = "days", defaultValue = "7") int days,
                                                @RequestParam(value = "actor", required = false) String actor,
                                                @RequestParam(value = "target", required = false) String target,
                                                @RequestParam(value = "action", required = false) String action,
                                                @RequestParam(value = "keyword", required = false) String keyword,
                                                @RequestParam(value = "page", defaultValue = "1") int page,
                                                @RequestParam(value = "size", defaultValue = "50") int size,
                                                @RequestParam(value = "tenant", required = false) String tenant,
                                                HttpServletRequest request) {
        return webService.list(days, actor, target, action, keyword, page, size, tenant, request);
    }

    @Operation(summary = "合规导出（CSV）",
            description = "按同一套查询条件导出 CSV（最多 10 万行，逐批写出）。导出头部含留存期与链校验结论，"
                    + "接收方能判断这份材料是否完整可信")
    @Permission("audit:read")
    @GetMapping("/export")
    public void export(@RequestParam(value = "days", defaultValue = "30") int days,
                       @RequestParam(value = "actor", required = false) String actor,
                       @RequestParam(value = "action", required = false) String action,
                       @RequestParam(value = "keyword", required = false) String keyword,
                       @RequestParam(value = "tenant", required = false) String tenant,
                       HttpServletRequest request,
                       HttpServletResponse response) throws IOException {
        webService.export(days, actor, action, keyword, tenant, request, response);
    }

    @Operation(summary = "哈希链校验",
            description = "逐副本按序号验审计链：报告序号断裂、链头不接、内容被改写三类断点。"
                    + "problems 为空＝这份审计自校验通过（留存清理删掉的最老一批不算断点）")
    @Permission("audit:verify")
    @GetMapping("/verify")
    public ResultJson<AuditVerifyVo> verify(@RequestParam(value = "maxRows", defaultValue = "50000") int maxRows,
                                                  HttpServletRequest request) {
        return webService.verify(maxRows, request);
    }
}
