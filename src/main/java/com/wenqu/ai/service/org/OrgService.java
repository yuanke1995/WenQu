package com.wenqu.ai.service.org;

import java.io.IOException;
import java.io.Writer;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.DepartmentMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Department;
import com.wenqu.ai.model.User;
import com.wenqu.ai.vo.org.DepartmentVo;
import com.wenqu.ai.vo.user.MemberOverviewVo;
import com.wenqu.ai.vo.user.UserBatchVo;
import com.wenqu.ai.vo.user.UserCreatedVo;
import com.wenqu.ai.vo.user.UserPageVo;
import com.wenqu.ai.service.session.SessionArchivePreference;
import com.wenqu.ai.vo.user.UserPreferenceVo;
import com.wenqu.ai.vo.user.UserRowVo;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.user.UserRoleService;
import lombok.RequiredArgsConstructor;

/**
 * 组织管理：部门与用户的增删改查（供「成员管理」页与「共享范围」选择器使用）。
 * <p>
 * 鉴权仍由前置网关完成；本服务只维护画像/归属（部门、角色、状态）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class OrgService {
    /** 统一审计事件：同一份格式串派生日志与结构化事件，不再两处抄 */
    private final AuditService audit;

    private static final String UID_PATTERN = "[A-Za-z0-9_@.\\-]+";
    private static final int NAME_MAX = 100;

    private final DepartmentMapper departmentMapper;
    private final UserMapper userMapper;
    private final ModelRegistryService modelRegistryService;
    private final UserRoleService userRoleService;
    private final OrgMemberQueryService queryService;
    private final OrgMemberWriteService writeService;
    private final OrgAvatarService avatarService;

    // ==================== 部门 ====================

    public List<DepartmentVo> listDepartments() {
        return departmentMapper.selectList(
                        new LambdaQueryWrapper<Department>().orderByAsc(Department::getName))
                .stream().map(OrgService::deptVo).toList();
    }

    /** 部门实体 → 视图。 */
    private static DepartmentVo deptVo(Department d) {
        return new DepartmentVo(d.getId(), d.getName(), d.getDescription(), d.getParentId(),
                d.getDeleted(), d.getCreateTime(), d.getUpdateTime());
    }

    /** 新建部门（树形：parentId 空=根；父须存在） */
    public DepartmentVo createDepartment(String name, String description, String parentId) {
        String n = normalizeName(name, "部门名称");
        ensureDeptNameUnique(n, null);
        Department d = new Department();
        d.setParentId(validateDeptParent(parentId, null));
        d.setName(n);
        d.setDescription(trimOrNull(description));
        departmentMapper.insert(d);
        audit.record("[AUDIT] 新建部门 id={} name={} parent={}", d.getId(), n, d.getParentId());
        return deptVo(d);
    }

    /** 修改部门：父级变更做环检测（父不能是自己或自己的后代） */
    public void updateDepartment(String id, String name, String description, String parentId) {
        Department d = departmentMapper.selectById(id);
        if (d == null){ throw new BizException("部门不存在"); }
        String n = normalizeName(name, "部门名称");
        ensureDeptNameUnique(n, id);
        d.setParentId(validateDeptParent(parentId, id));
        d.setName(n);
        d.setDescription(trimOrNull(description));
        departmentMapper.updateById(d);
        audit.record("[AUDIT] 编辑部门 id={} name={} parent={}", id, n, d.getParentId());
    }

    /**
     * 删除部门：先校验无用户挂靠、无子部门；物理删除
     * （见 DepartmentMapper 注释，规避软删 + uk_name 的名称占位问题）。
     */
    public void deleteDepartment(String id) {
        Department d = departmentMapper.selectById(id);
        if (d == null){ throw new BizException("部门不存在"); }
        Long used = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getDepartmentId, id));
        if (used != null && used > 0) {
            throw new BizException("该部门下仍有 " + used + " 名用户，请先调整其归属");
        }
        Long children = departmentMapper.selectCount(
                new LambdaQueryWrapper<Department>().eq(Department::getParentId, id));
        if (children != null && children > 0) {
            throw new BizException("该部门下仍有 " + children + " 个子部门，请先删除或移出子部门");
        }
        departmentMapper.hardDeleteById(id);
        audit.record("[AUDIT] 删除部门 id={} name={}", id, d.getName());
    }

    // ==================== 用户 ====================

    public List<User> listUsers() {
        return queryService.listUsers();
    }

    /**
     * 用户列表（含多角色）：User 全字段 + {@code roles}（角色集，多角色数据源）+
     * {@code role}（主角色，管理员优先——前端单角色展示的兼容口径）。
     */
    public List<UserRowVo> listUsersWithRoles() {
        return queryService.listUsersWithRoles();
    }

    /** 分页单页上限（前端可选 20/50/100；截住是防有人拿 size 参数把全表再捞一遍） */

    /** 成员筛选/分页条件包：分页查询与 CSV 导出共用同一套筛选口径。 */
    public record MemberFilter(String keyword, String departmentId, Integer status, Boolean locked,
                               Integer minFail, Integer inactiveDays, Boolean loggedInToday,
                               String authSource, String roleSource, boolean unassigned,
                               int page, int size) {
    }

    /**
     * 成员分页查询（含成员管理页新增的两个筛选维度）。
     * <p>{@code authSource}：认证方式——空=不限，{@code local}=本地账号（无外部绑定），否则为认证源 id。
     * {@code roleSource}：角色来源——空=不限，{@code manual} / {@code idp}。
     * <p>这两个维度落在关联表上（c_ai_user_identity / c_ai_user_role），走子查询而非把 uid 全量拉回内存
     * 再 IN 过滤——成员到万级时 IN 列表会撑爆 SQL 长度。
     */
    public UserPageVo pageUsers(MemberFilter f) {
        return queryService.pageUsers(f);
    }

    /** 单条成员批量操作的载荷（动作 + 目标值），batchUsers 逐人循环共用。 */
    public record BatchOp(String action, String departmentId, List<String> addRoles, Integer status,
                          boolean onlyIfBlank) {
    }

    public UserBatchVo batchUsers(BatchOp op, List<String> uids) {
        return writeService.batchUsers(uids, op);
    }

    /**
     * 导出成员名单为 CSV（与列表同一套筛选条件）。
     * <p>写 CSV 的行数上限 {@link OrgMemberQueryService#EXPORT_MAX_ROWS}：万级名单一次性导出既慢又没人会打开，
     * 超限时截断并在末尾标注——不能静默只导出一半。
     */
    public long exportMembersCsv(MemberFilter f, Writer w) throws IOException {
        return queryService.exportMembersCsv(f, w);
    }

    /** 导出行数上限（超出即截断并标注，不静默少导） */
    public static final int EXPORT_MAX_ROWS = OrgMemberQueryService.EXPORT_MAX_ROWS;

    /**
     * 成员域概览（成员管理页首屏统计条）：规模 + 风险 + 在途事项。
     * <p>只读聚合，不写任何表、不影响鉴权缓存；失败时由前端降级为「—」，列表照常可用。
     * <p>口径说明：
     * <ul>
     *   <li>在途邀请数来自本租户的租户邀请表（{@code effectiveStatus=active}）；</li>
     *   <li>临期授权 = 7 天内到期的角色绑定行（过期行不算——过期即失效）；</li>
     *   <li>认证方式分布中「本地账号」= 没有任何外部身份绑定（不能靠总数减，重复绑定会算错）。</li>
     * </ul>
     */
    public MemberOverviewVo memberOverview() {
        return queryService.memberOverview();
    }

    /** 新建用户（必须设置初始密码，否则无法登录；角色须为角色表中启用的角色；落多角色表） */
    public UserCreatedVo createUser(String uid, String username, String departmentId, List<String> roles,
                                    String password) {
        // 成员管理是平台动作：判据与理由见已拆出的写路径协作者
        User u = writeService.createUser(uid, username, departmentId, roles, password);
        return new UserCreatedVo(u.getUid(), u.getUsername(), u.getEmail(), u.getDepartmentId(),
                u.getTenantId(), u.getStatus(), u.getLoginFailCount(), u.getLockedUntil(), u.getTokenEpoch(),
                u.getLastLoginTime(), u.getDefaultModel(), u.getMemoryEnabled(), u.getAvatar(),
                u.getMenuPref(), u.getCreateTime(), u.getUpdateTime());
    }

    /** 本人设置通知邮箱（空=清除）。只做基本格式校验，不做邮箱归属验证（本版没有验证码通道）。 */
    public void updateEmail(String uid, String email) {
        writeService.updateEmail(uid, email);
    }

    /** 成员编辑载荷：资料、部门、手动角色、状态与角色到期时刻。 */
    public record UserUpdate(String uid, String username, String departmentId, List<String> roles, Integer status,
                             Map<String, LocalDateTime> roleExpires) {
        public UserUpdate {
            roleExpires = roleExpires == null ? Map.of() : roleExpires;
        }
    }

    public void updateUser(UserUpdate u) {
        writeService.updateUser(u);
    }

    public void deleteUser(String uid) {
        writeService.deleteUser(uid);
    }

    /**
     * 解绑单点登录：清除该账号在统一身份表（{@code c_ai_user_identity}）中的全部外部身份绑定。
     * 解绑后须重新走对应 IdP 登录才能再次绑定。
     */
    public void unbindOidc(String uid) {
        writeService.unbindOidc(uid);
    }

    /**
     * 逐源解绑：只清除该账号在指定认证源下的外部身份绑定，其他认证源绑定不动。
     * 解绑后须重新走对应认证源登录才能再次绑定。
     */
    public void unbindIdentity(String uid, String providerId) {
        writeService.unbindIdentity(uid, providerId);
    }

    // ==================== 个人偏好（个人设置） ====================

    /**
     * 个人偏好读取：个人默认聊天模型（引用，空=未设默认）+ 可用聊天模型清单。
     * 个人偏好不含重排/视觉模型（重排归知识库检索设置；聊天图片理解只看模型能力位）。
     */
    public UserPreferenceVo getPreference(String uid, String role) {
        User u = userMapper.selectById(uid);
        String defaultModel = u == null ? null : u.getDefaultModel();
        // 个人默认模型是否还能用（停用供应商 / 从模型列表移除之后，这一列不会自己变）：
        // 界面上「进入系统就知道」，而不是每轮撞一次上游报错
        String issue = defaultModel == null || defaultModel.isBlank() ? ""
                : modelRegistryService.issueText(modelRegistryService
                        .referenceUsability(defaultModel, uid, role).issue());
        return new UserPreferenceVo(
                defaultModel,
                issue,
                // 用户级长期记忆开关（null=历史行缺省，视为开）：个人设置「长期记忆」页开关数据源
                u == null || !Integer.valueOf(0).equals(u.getMemoryEnabled()),
                // 会话自动归档（null=历史行缺省，视为关）：个人设置「归档管理」页数据源
                SessionArchivePreference.enabledOf(u),
                SessionArchivePreference.daysOf(u),
                modelRegistryService.available(ModelRegistryService.TYPE_CHAT, uid, role));
    }

    /**
     * 设置个人偏好（多槽位，字段缺省(null)=不修改，空串=清除）：
     * 个人默认模型校验引用有效、对本人可用（平台级 + 自己登记的个人级）、且登记类型与槽位一致（防选到不可用模型）。
     * memoryEnabled=用户级长期记忆自动提炼开关（Boolean，null=不修改）。
     * 向量不提供个人默认（向量空间与索引一一对应，归知识库）；重排/视觉也不提供个人默认
     * （重排归知识库检索设置；聊天图片理解只看模型能力位，见 ChatService）。
     */
    public void setPreference(String uid, String chatRef, Boolean memoryEnabled,
                              Boolean autoArchiveEnabled, Integer autoArchiveDays) {
        User u = userMapper.selectById(uid);
        if (u == null){ throw new BizException("用户不存在"); }
        String role = userRoleService.primaryRole(uid);
        if (chatRef != null) {
            String v = chatRef.trim();
            validateDefaultModel(v, ModelRegistryService.TYPE_CHAT, "聊天", uid, role);
            u.setDefaultModel(v.isEmpty() ? null : v);
        }
        if (memoryEnabled != null) {
            u.setMemoryEnabled(Boolean.TRUE.equals(memoryEnabled) ? 1 : 0);
        }
        SessionArchivePreference.apply(u, autoArchiveEnabled, autoArchiveDays);
        userMapper.updateById(u);
        audit.record("[AUDIT] 个人偏好已更新 uid={} chat={} memoryEnabled={} autoArchive={}/{}",
                uid,
                chatRef == null ? "(未改)" : chatRef.isBlank() ? "(清空)" : chatRef,
                memoryEnabled == null ? "(未改)" : memoryEnabled,
                autoArchiveEnabled == null ? "(未改)" : autoArchiveEnabled,
                autoArchiveDays == null ? "(未改)" : autoArchiveDays);
    }

    /**
     * 本人的「自动提炼记忆」是否开着（null=历史行缺省，视为开）。
     * <p>框架引擎按它决定这一路的 {@code MemoryConfig.flushTrigger}：关掉的只是每轮收尾的提炼，
     * 已沉淀的 {@code MEMORY.md} 照常注入——与个人设置里那句「仅关生成，不关注入」一致。
     */
    public boolean memoryFlushEnabled(String uid) {
        User u = uid == null || uid.isBlank() ? null : userMapper.selectById(uid);
        return u == null || !Integer.valueOf(0).equals(u.getMemoryEnabled());
    }

    /**
     * 本人修改个人资料：username/avatar 各自缺省(null)=不修改；avatar 空串=清除头像（回落昵称首字）。
     * 昵称校验唯一性；头像写入走 setAvatar（含旧上传图清理、取值合法性校验）。
     */
    public void updateOwnProfile(String uid, String username, String avatar) {
        if (uid == null || uid.isBlank()){ throw new BizException("未登录"); }
        if (userMapper.selectById(uid) == null){ throw new BizException("用户不存在"); }
        if (username != null) {
            String name = normalizeName(username, "昵称");
            ensureUsernameUnique(name, uid);
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getUid, uid).set(User::getUsername, name));
            audit.record("[AUDIT] 用户修改昵称 uid={} username={}", uid, name);
        }
        if (avatar != null) {
            setAvatar(uid, avatar);
        }
    }

    /**
     * 设置头像（本人）：avatar 语义——null=不修改；""=清除（回落昵称首字）；
     * 以 /ai/images/avatar/ 开头=上传图片 URL；其余=emoji 字符（原样存库，前端渲染为表情块）。
     * 旧头像是上传图片且被替换/清除时删除磁盘文件，避免孤儿文件累积。
     */
    public String setAvatar(String uid, String avatar) {
        return avatarService.setAvatar(uid, avatar);
    }

    /** 上传头像图片（本人）：校验类型/大小/魔数 → 落盘 images/avatar/ → 写入用户头像（含旧文件清理），返回访问 URL */
    public String uploadAvatar(String uid, MultipartFile file) {
        return avatarService.uploadAvatar(uid, file);
    }

    /** 校验个人默认模型引用：存在、对本人可用、且登记类型与槽位一致（未登记类型放行——遗留手填名兼容；期望 vision 时放宽——vision/omni 或具备图片理解能力的模型均通过） */
    private void validateDefaultModel(String ref, String expectedType, String label, String uid, String role) {
        if (ref.isEmpty()){ return; }
        // 归属校验：引用他人登记的个人级供应商一律拒绝（该 Key 属于别人）
        modelRegistryService.assertUsable(ref, uid, role);
        if (modelRegistryService.resolveReference(ref) == null) {
            throw new BizException("默认模型无效或已被删除，请重新选择");
        }
        if (!modelRegistryService.referenceMatchesType(ref, expectedType)) {
            String type = modelRegistryService.referenceType(ref);
            throw new BizException("个人默认" + label + "模型需为" + label + "类型（当前所选为 " + type + " 类型）");
        }
    }

    // ==================== 校验工具 ====================

    private static String normalizeName(String name, String label) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()){ throw new BizException(label + "不能为空"); }
        if (n.length() > NAME_MAX){ throw new BizException(label + "过长（最多 " + NAME_MAX + " 字）"); }
        return n;
    }

    /** 部门父级校验：存在性 + 环检测（父不能是自己或自己的后代；深度硬上限防脏数据成环） */
    private String validateDeptParent(String parentId, String selfId) {
        String p = trimOrNull(parentId);
        if (p == null){ return null; }
        if (p.equals(selfId)){ throw new BizException("父部门不能是自己"); }
        if (departmentMapper.selectById(p) == null){ throw new BizException("指定的父部门不存在"); }
        String cursor = p;
        for (int i = 0; i < 50 && cursor != null; i++) {
            if (cursor.equals(selfId)){ throw new BizException("父部门不能是其自身的后代（会成环）"); }
            Department cur = departmentMapper.selectById(cursor);
            cursor = cur == null ? null : cur.getParentId();
        }
        return p;
    }

    private void ensureDeptNameUnique(String name, String excludeId) {
        LambdaQueryWrapper<Department> q = new LambdaQueryWrapper<Department>().eq(Department::getName, name);
        if (excludeId != null){ q.ne(Department::getId, excludeId); }
        Long c = departmentMapper.selectCount(q);
        if (c != null && c > 0){ throw new BizException("部门名称已存在"); }
    }

    /** 昵称全库唯一（仅展示用，不参与登录） */
    private void ensureUsernameUnique(String username, String excludeUid) {
        LambdaQueryWrapper<User> q = new LambdaQueryWrapper<User>().eq(User::getUsername, username);
        if (excludeUid != null){ q.ne(User::getUid, excludeUid); }
        Long c = userMapper.selectCount(q);
        if (c != null && c > 0){ throw new BizException("昵称已被占用"); }
    }

    private static String trimOrNull(String s) {
        if (s == null){ return null; }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
