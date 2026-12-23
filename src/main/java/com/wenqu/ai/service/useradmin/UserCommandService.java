package com.wenqu.ai.service.useradmin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.UserBatchRequest;
import com.wenqu.ai.dto.UserCreateRequest;
import com.wenqu.ai.dto.UserEmailRequest;
import com.wenqu.ai.dto.UserPasswordRequest;
import com.wenqu.ai.dto.UserPreferenceRequest;
import com.wenqu.ai.dto.UserProfileRequest;
import com.wenqu.ai.dto.UserUpdateRequest;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.service.auth.AuthService;
import com.wenqu.ai.service.org.OrgService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.user.AvatarUploadVo;
import com.wenqu.ai.vo.user.UserBatchVo;
import com.wenqu.ai.vo.user.UserCreatedVo;
import lombok.RequiredArgsConstructor;

/**
 * 用户写操作：批量改归属/角色/状态、新建、重置密码、改邮箱、更新资料/角色有效期、删除、解绑身份、
 * 个人偏好/资料保存、头像上传与缓存失效联动。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class UserCommandService {

    private final OrgService orgService;
    private final AuthService authService;
    private final RoleService roleService;
    private final FrameworkSessions frameworkSessions;

    public ResultJson<UserBatchVo> batch(UserBatchRequest body) {
        String action = str(body == null ? null : body.getAction());
        List<String> uids = strings(body == null ? null : body.getUids());
        List<String> roles = body == null || body.getRoles() == null ? null : strings(body.getRoles());
        Integer status = body == null || body.getStatus() == null ? null
                : Integer.parseInt(String.valueOf(body.getStatus()));
        boolean onlyIfBlank = Boolean.parseBoolean(String.valueOf(body == null ? null : body.getOnlyIfBlank()));
        return ResultJson.ok(orgService.batchUsers(new OrgService.BatchOp(action,
                str(body == null ? null : body.getDepartmentId()), roles, status, onlyIfBlank), uids));
    }

    public ResultJson<UserCreatedVo> create(UserCreateRequest body) {
        List<String> roles = strings(body == null ? null : body.getRoles());
        if (roles == null) {
            roles = new ArrayList<>();
        }
        if (roles.isEmpty()) {
            roles.add("user");
        }
        return ResultJson.ok(orgService.createUser(str(body == null ? null : body.getUid()),
                str(body == null ? null : body.getUsername()),
                str(body == null ? null : body.getDepartmentId()),
                roles, str(body == null ? null : body.getPassword())), "已创建");
    }

    public ResultJson<String> resetPassword(String uid, UserPasswordRequest body) {
        if (!roleService.isAdminAny(RequestUser.roles()) && !RequestUser.uid().equals(uid)) {
            return ResultJson.error(403, "仅可修改自己的密码");
        }
        authService.resetPassword(uid, str(body == null ? null : body.getPassword()));
        return ResultJson.ok("密码已重置");
    }

    public ResultJson<String> updateEmail(UserEmailRequest body) {
        orgService.updateEmail(RequestUser.uid(), str(body == null ? null : body.getEmail()));
        return ResultJson.ok("已保存");
    }

    public ResultJson<String> update(String uid, UserUpdateRequest body) {
        Integer status = body == null || body.getStatus() == null ? null
                : Integer.parseInt(String.valueOf(body.getStatus()));
        List<String> roles = body == null || body.getRoles() == null ? null
                : body.getRoles().stream().map(String::valueOf).toList();
        Map<String, java.time.LocalDateTime> roleExpires = new LinkedHashMap<>();
        if (body != null && body.getRoleExpires() != null) {
            for (Map.Entry<String, Object> e : body.getRoleExpires().entrySet()) {
                parseExpire(e, roleExpires);
            }
        }
        orgService.updateUser(new OrgService.UserUpdate(uid, str(body == null ? null : body.getUsername()),
                str(body == null ? null : body.getDepartmentId()), roles, status, roleExpires));
        return ResultJson.ok("已保存");
    }

    private static void parseExpire(Map.Entry<String, Object> e, Map<String, java.time.LocalDateTime> out) {
        if (e.getKey() == null || e.getValue() == null) {
            return;
        }
        String v = String.valueOf(e.getValue()).trim();
        if (v.isEmpty()) {
            return;
        }
        try {
            out.put(String.valueOf(e.getKey()), java.time.LocalDateTime.parse(
                    v.length() > 10 && v.indexOf('T') < 0 ? v.replace(' ', 'T') : v));
        } catch (Exception ignored) {
        }
    }

    public ResultJson<String> delete(String uid) {
        orgService.deleteUser(uid);
        return ResultJson.ok("已删除");
    }

    public ResultJson<String> unbindOidc(String uid) {
        orgService.unbindOidc(uid);
        return ResultJson.ok("已解绑单点登录");
    }

    public ResultJson<String> unbindIdentity(String uid, String providerId) {
        orgService.unbindIdentity(uid, providerId);
        return ResultJson.ok("已解绑");
    }

    public ResultJson<String> setPreference(UserPreferenceRequest body) {
        String uid = RequestUser.uid();
        Boolean memoryEnabled = body != null && body.isMemoryEnabledPresent()
                ? bool(body.getMemoryEnabled()) : null;
        Boolean autoArchiveEnabled = body != null && body.isAutoArchiveEnabledPresent()
                ? bool(body.getAutoArchiveEnabled()) : null;
        Integer autoArchiveDays = body != null && body.isAutoArchiveDaysPresent()
                ? intOrNull(body.getAutoArchiveDays()) : null;
        orgService.setPreference(uid,
                body != null && body.isDefaultModelPresent() ? str(body.getDefaultModel()) : null,
                memoryEnabled, autoArchiveEnabled, autoArchiveDays);
        if (memoryEnabled != null) {
            frameworkSessions.markConfigStale(uid);
        }
        return ResultJson.ok("已保存");
    }

    /** 数字偏好解析：非数字（含字符串数字以外形态）返回 null，由 OrgService 的白名单校验兜底。 */
    private static Integer intOrNull(Object v) {
        if (v instanceof Number n){ return n.intValue(); }
        try {
            return v == null ? null : Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new com.wenqu.ai.common.BizException("归档天数仅支持 3/7/15/30");
        }
    }

    public ResultJson<String> updateOwnProfile(UserProfileRequest body) {
        orgService.updateOwnProfile(RequestUser.uid(),
                body != null && body.isUsernamePresent() ? str(body.getUsername()) : null,
                body != null && body.isAvatarPresent() ? str(body.getAvatar()) : null);
        return ResultJson.ok("已保存");
    }

    public ResultJson<AvatarUploadVo> uploadAvatar(MultipartFile file) {
        return ResultJson.ok(new AvatarUploadVo(orgService.uploadAvatar(RequestUser.uid(), file)));
    }

    private static List<String> strings(List<Object> raw) {
        if (raw == null) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (Object x : raw) {
            if (x != null) {
                out.add(String.valueOf(x));
            }
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Boolean bool(Object o) {
        if (o == null) {
            return null;
        }
        String s = String.valueOf(o).trim();
        if ("1".equals(s) || "true".equalsIgnoreCase(s)) {
            return Boolean.TRUE;
        }
        if ("0".equals(s) || "false".equalsIgnoreCase(s)) {
            return Boolean.FALSE;
        }
        throw new IllegalArgumentException("memoryEnabled 需为布尔值");
    }
}
