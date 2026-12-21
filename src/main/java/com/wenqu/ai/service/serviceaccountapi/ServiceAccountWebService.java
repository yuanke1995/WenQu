package com.wenqu.ai.service.serviceaccountapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ServiceAccountCreateRequest;
import com.wenqu.ai.dto.ServiceAccountUpdateRequest;
import com.wenqu.ai.model.ServiceAccount;
import com.wenqu.ai.service.org.ServiceAccountService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.vo.serviceaccount.ServiceAccountCreatedVo;
import com.wenqu.ai.vo.serviceaccount.ServiceAccountTokenVo;
import com.wenqu.ai.vo.serviceaccount.ServiceAccountVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/** 服务账号 CRUD、令牌签发/轮换与角色查询编排。 */
@Service
@RequiredArgsConstructor
public class ServiceAccountWebService {

    private final ServiceAccountService serviceAccountService;
    private final UserRoleService userRoleService;

    public ResultJson<List<ServiceAccountVo>> list() {
        return ResultJson.ok(serviceAccountService.list());
    }

    public ResultJson<ServiceAccountCreatedVo> create(ServiceAccountCreateRequest body) {
        List<String> roles = strList(body == null ? null : body.getRoles());
        LocalDateTime expireAt = parseTime(body == null ? null : body.getExpireAt());
        Object[] r = serviceAccountService.create(str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()), roles, expireAt);
        ServiceAccount acc = (ServiceAccount) r[0];
        return ResultJson.ok(new ServiceAccountCreatedVo(acc.getId(), acc.getName(), String.valueOf(r[1]),
                "明文只此一次：立即保存，关闭后只能轮换重发"), "已创建");
    }

    public ResultJson<String> update(String id, ServiceAccountUpdateRequest body) {
        boolean touchExpire = body != null && body.isExpireAtPresent();
        Object status = body == null ? null : body.getStatus();
        serviceAccountService.update(id, new ServiceAccountService.ServiceAccountUpdate(
                str(body == null ? null : body.getName()),
                str(body == null ? null : body.getDescription()),
                status == null ? null : Integer.parseInt(String.valueOf(status)),
                touchExpire ? parseTime(body.getExpireAt()) : null, touchExpire));
        return ResultJson.ok("已保存");
    }

    public ResultJson<ServiceAccountTokenVo> rotate(String id) {
        return ResultJson.ok(new ServiceAccountTokenVo(serviceAccountService.rotateToken(id)), "已轮换");
    }

    public ResultJson<String> delete(String id) {
        serviceAccountService.delete(id);
        return ResultJson.ok("已删除");
    }

    public ResultJson<List<String>> roles(String id) {
        return ResultJson.ok(userRoleService.rolesOf(ServiceAccountService.UID_PREFIX + id));
    }

    private static String str(Object v) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static List<String> strList(Object v) {
        if (!(v instanceof List<?> l)){ return null; }
        return l.stream().map(String::valueOf).map(String::trim).filter(x -> !x.isEmpty()).toList();
    }

    private static LocalDateTime parseTime(Object v) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        try {
            return LocalDateTime.parse(s.contains("T") ? s : s.replace(' ', 'T'));
        } catch (Exception e) {
            throw new BizException("时间格式不合法（应为 ISO，如 2026-12-31T23:59:59）");
        }
    }
}
