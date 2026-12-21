package com.wenqu.ai.controller;

import com.wenqu.ai.vo.provider.ProviderProbeVo;
import com.wenqu.ai.vo.user.AvatarUploadVo;
import com.wenqu.ai.vo.user.MemberOverviewVo;
import com.wenqu.ai.vo.user.UserBatchVo;
import com.wenqu.ai.vo.user.UserCreatedVo;
import com.wenqu.ai.vo.user.UserPageVo;
import com.wenqu.ai.vo.user.UserPreferenceVo;
import com.wenqu.ai.vo.user.UserRowVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.UserBatchRequest;
import com.wenqu.ai.dto.UserCreateRequest;
import com.wenqu.ai.dto.UserEmailRequest;
import com.wenqu.ai.dto.UserPageQuery;
import com.wenqu.ai.dto.UserPasswordRequest;
import com.wenqu.ai.dto.UserPreferenceRequest;
import com.wenqu.ai.dto.UserProfileRequest;
import com.wenqu.ai.dto.UserSettingsRequest;
import com.wenqu.ai.dto.UserUpdateRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.useradmin.UserCommandService;
import com.wenqu.ai.service.useradmin.UserQueryService;
import com.wenqu.ai.service.useradmin.UserSettingsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 用户管理：列表供「共享范围」选择器使用，增删改供「成员管理」页使用。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；查询/命令/个人设置在 service.useradmin 下三个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/user")
@RequiredArgsConstructor
@Tag(name = "用户管理", description = "用户增删改查")
public class UserController {

    private final UserQueryService queryService;
    private final UserCommandService commandService;
    private final UserSettingsService settingsService;

    @Operation(summary = "用户列表", description = "返回全部用户（按昵称升序）：User 全字段 + roles（角色集）+ role（主角色）")
    @Permission("user:read")
    @GetMapping("/list")
    public ResultJson<List<UserRowVo>> list() {
        return queryService.list();
    }

    @Operation(summary = "成员域概览", description = "成员管理页首屏统计条：在册/启用/禁用/未分配部门/今日登录/长期未登录/锁定中，"
            + "在途邀请数、7 天内临期授权数、认证方式分布、部门人数分布。只读聚合，不参与鉴权判定")
    @Permission("user:read")
    @GetMapping("/overview")
    public ResultJson<MemberOverviewVo> overview() {
        return queryService.overview();
    }

    @Operation(summary = "成员分页查询", description = "关键字（昵称/登录账号）与部门、状态在库侧过滤，按最近登录倒序分页；"
            + "另支持会话治理的风险口径：locked=true（锁定中）、minFail（连续失败阈值）、inactiveDays（长期未登录）。"
            + "authSource=local 表示只看本地账号（无外部身份绑定），否则为认证源 id；roleSource=manual|idp 按角色授予来源过滤。"
            + "返回 {total, items, page, size}，items 字段口径同 /user/list")
    @Permission("user:read")
    @GetMapping("/page")
    public ResultJson<UserPageVo> page(@ModelAttribute UserPageQuery query) {
        return queryService.page(query);
    }

    @Operation(summary = "批量操作成员", description = "{\"action\":\"setDepartment|addRoles|setStatus\","
            + " \"uids\":[\"a\",\"b\"], "
            + "\"departmentId\":\"d1\", \"roles\":[\"admin\"], \"status\":1, \"onlyIfBlank\":false}；"
            + "逐条独立成败，返回 {succeeded:[uid...], failed:[{uid, reason}]}。IdP 授予的角色不可改，"
            + "批量追加命中时该条失败并给出原因")
    @Permission("user:write")
    @PostMapping("/batch")
    public ResultJson<UserBatchVo> batch(@RequestBody UserBatchRequest body) {
        return commandService.batch(body);
    }

    @Operation(summary = "导出成员名单 CSV", description = "参数与 /user/page 一致，导出当前筛选条件下的全部成员；"
            + "行数上限 10000，超出即截断并在文件末尾标注")
    @Permission("user:read")
    @GetMapping("/export")
    public void export(@ModelAttribute UserPageQuery query, HttpServletResponse response) throws IOException {
        queryService.export(query, response);
    }

    @Operation(summary = "新建用户", description = "{\"uid\":\"alice\",\"username\":\"Alice\","
            + "\"password\":\"必填\",\"departmentId\":\"可选\",\"roles\":[\"user\"]}")
    @Permission("user:write")
    @PostMapping
    public ResultJson<UserCreatedVo> create(@RequestBody UserCreateRequest body) {
        return commandService.create(body);
    }

    @Operation(summary = "重置密码", description = "{\"password\":\"新密码\"}；同时清除登录失败锁定。"
            + "普通用户仅可改自己的密码（本端点对普通用户开放，改别人由管理员端点拦截）")
    @Permission("self:password")
    @PutMapping("/{uid}/password")
    public ResultJson<String> resetPassword(
            @Parameter(description = "登录账号（uid）")
            @PathVariable("uid") String uid,
            @RequestBody UserPasswordRequest body) {
        return commandService.resetPassword(uid, body);
    }

    @Operation(summary = "设置本人通知邮箱", description = "{\"email\":\"name@company.com\"}；空串=清除（不再接收邮件外发）")
    @Permission("self:preference")
    @PutMapping("/email")
    public ResultJson<String> updateEmail(@RequestBody UserEmailRequest body) {
        return commandService.updateEmail(body);
    }

    @Operation(summary = "修改用户", description = "{\"username\":\"\",\"departmentId\":\"\","
            + "\"roles\":[\"user\",\"admin\"],\"status\":1|0}；roles 为角色集（manual 全量替换）")
    @Permission("user:write")
    @PutMapping("/{uid}")
    public ResultJson<String> update(
            @Parameter(description = "登录账号（uid）")
            @PathVariable("uid") String uid,
            @RequestBody UserUpdateRequest body) {
        return commandService.update(uid, body);
    }

    @Operation(summary = "删除用户", description = "最后一名超级管理员不可删除")
    @Permission("user:delete")
    @DeleteMapping("/{uid}")
    public ResultJson<String> delete(@Parameter(description = "登录账号（uid）") @PathVariable("uid") String uid) {
        return commandService.delete(uid);
    }

    @Operation(summary = "解绑 OIDC 单点登录", description = "清除该账号在统一身份表的全部外部身份绑定；解绑后须重新走对应 IdP 登录才能再次绑定。仅管理员可操作他人")
    @Permission("user:delete")
    @DeleteMapping("/{uid}/oidc-binding")
    public ResultJson<String> unbindOidc(@Parameter(description = "登录账号（uid）") @PathVariable("uid") String uid) {
        return commandService.unbindOidc(uid);
    }

    @Operation(summary = "逐源解绑身份", description = "只清除该账号在指定认证源下的外部身份绑定，其他认证源不动；解绑后须重新走对应认证源登录才能再次绑定。仅管理员可操作他人")
    @Permission("user:delete")
    @DeleteMapping("/{uid}/identity-binding/{providerId}")
    public ResultJson<String> unbindIdentity(@Parameter(description = "登录账号（uid）") @PathVariable("uid") String uid,
                                     @Parameter(description = "认证源 id")
                                     @PathVariable("providerId") String providerId) {
        return commandService.unbindIdentity(uid, providerId);
    }

    @Operation(summary = "个人偏好读取", description = "本人个人设置：defaultModel（个人默认聊天模型引用，空=跟随系统全局）+ models（可用聊天模型清单，选择器数据源）")
    @Permission("self:preference")
    @GetMapping("/preference")
    public ResultJson<UserPreferenceVo> preference() {
        return queryService.preference();
    }

    @Operation(summary = "设置个人偏好", description = "{\"defaultModel\":\"引用\",\"memoryEnabled\":true|false}；"
            + "字段缺省(null)=不修改，空串=清除；个人默认聊天模型在会话未手动切换时生效。"
            + "memoryEnabled=用户级长期记忆自动提炼开关（仅关生成，已存记忆仍注入）。"
            + "重排/记忆向量等「模型默认」不走本端点：重排归知识库检索设置绑定；问答对生成与 GraphRAG 抽取"
            + "已回落个人默认聊天模型（本端点的 defaultModel），无需单独配置")
    @Permission("self:preference")
    @PutMapping("/preference")
    public ResultJson<String> setPreference(@RequestBody UserPreferenceRequest body) {
        return commandService.setPreference(body);
    }

    @Operation(summary = "修改我的资料", description = "{\"username\":\"新昵称\",\"avatar\":\"emoji 或上传图片 URL 或空串清除\"}；"
            + "仅本人（uid 取登录态，不可改 uid）；字段缺省(null)=不修改，avatar 空串=清除头像回落昵称首字。"
            + "头像图片地址须为本人上传返回的 /ai/images/avatar/ 路径（防止存入任意 URL）")
    @Permission("self:preference")
    @PutMapping("/profile")
    public ResultJson<String> updateOwnProfile(@RequestBody UserProfileRequest body) {
        return commandService.updateOwnProfile(body);
    }

    @Operation(summary = "上传我的头像", description = "multipart file（PNG/JPEG/GIF/WebP，≤2MB）；仅本人。"
            + "服务端校验图片类型与魔数、落盘到 images/avatar/、写入用户头像（自动清理旧上传图），返回 {url}（/ai/images/avatar/...）。"
            + "该 URL 是公开可访问的头像图（不可猜 UUID），可直接在 <img> 中加载，无需携带令牌")
    @Permission("self:preference")
    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResultJson<AvatarUploadVo> uploadAvatar(
            @Parameter(description = "头像图片")
            @RequestParam("file") MultipartFile file) {
        return commandService.uploadAvatar(file);
    }

    @Operation(summary = "个人偏好读取", description = "可个人设置的字段定义（config-schema.json 标记 personal）"
            + "+ 本人当前个人值 + 全局参照值（personalOnly 键无全局层，界面展示内置默认）。"
            + "原「回答偏好」五项已下线；当前在册：知识块填充上限（个人专属）、联网搜索整套"
            + "（服务商/Key/地址/请求模板——Key 密文存库不下发，敏感项以 ******** 掩码标记已设置）")
    @Permission("self:preference")
    @GetMapping("/settings")
    public ResultJson<Map<String, Object>> getSettings() {
        return settingsService.getSettings();
    }

    @Operation(summary = "联网搜索连通性探测", description = "按本人已保存的个人搜索配置（服务商/Key/地址/模板，"
            + "与运行时同口径）真实打一次 limit=1 的最小搜索，返回 {available, latencyMs, detail}；"
            + "个人页失焦即存，探测读到的就是刚保存的值。未配置任何个人搜索时探测的是平台内置 SearXNG")
    @Permission("self:preference")
    @PostMapping("/settings/websearch-probe")
    public ResultJson<ProviderProbeVo> probeWebSearch() {
        return settingsService.probeWebSearch();
    }

    @Operation(summary = "保存个人偏好", description = "扁平的 {配置键: 值}（键必须在 config-schema.json 标记 personal）；"
            + "字段缺省=不修改，空串=清除该项回落内置默认。"
            + "模型引用须归属本人登记（他人供应商拒用）且类型与字段一致；保存即生效（仅对本人问答/本人资源生效）")
    @Permission("self:preference")
    @PutMapping("/settings")
    public ResultJson<Map<String, String>> saveSettings(@RequestBody UserSettingsRequest body) {
        return settingsService.saveSettings(body);
    }
}
