package com.wenqu.ai.service.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.NotificationMapper;
import com.wenqu.ai.mapper.UserConfigMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.UserConfig;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.notify.NotificationListVo;
import com.wenqu.ai.vo.notify.NotificationRowVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.MailDispatchService;
import com.wenqu.ai.service.ops.WebPushNotifier;

/**
 * 站内通知服务：异步事件终态的用户可感知面。
 * <p>
 * - 产生：各异步链路的终态收口处调用 {@link #create}（解析队列 / 工作流收口 / 网页源刷新 /
 *   定时任务 / 对话轮与目标收口 / 人在回路待决）；
 *   接收人一律取自数据本身（文档 createdBy、run triggeredBy、会话行的 userId），与请求上下文无关——
 *   触发点都在后台线程（ThreadLocal 无登录态），不能读 {@code RequestUser}；
 * - 消费：铃铛接口（列表 / 未读数 / 已读），只按接收人 uid 过滤，别人不可见也不可标；
 * - 清理：{@link #cleanupExpired} 由 ScheduleCenter 按保留期物理删除（通知的生命周期与
 *   其指向的运行记录/解析任务同量级，过期即失去回溯价值）。
 * <p>
 * <b>旁路边界（设计语义，不是吞错误）</b>：通知是主链路（解析成功/运行终态/刷新收口）的
 * 附加产物，create 内部捕获一切异常只记 WARN——通知写不进去不允许拖死解析收口；
 * 排查入口是 [NOTIFY] 前缀日志，主链路错误照旧向上抛。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationMapper notificationMapper;
    private final UserConfigMapper userConfigMapper;
    private final ConfigService configService;
    /** Web Push：一条<b>新</b>通知落库后推给本人已订阅的设备（旁路，失败只记日志） */
    private final WebPushNotifier webPush;
    /** 邮件外发：落库后判规则并写投递台账；SMTP 发送由后台任务承担 */
    private final MailDispatchService mailDispatch;
    /** 待处理类通知的实时状态补全与自动归档 */
    private final NotificationActionableEnricher actionableEnricher;
    /** 管理员/平台级通知收件人解析 */
    private final NotificationRecipientResolver recipientResolver;

    /** 列表单次上限（防止一次拉爆；前端铃铛面板一屏足够） */
    private static final int LIST_MAX_LIMIT = 200;

    /**
     * 一条通知的载荷。
     *
     * @param uid      接收人（必填，空/SYSTEM 直接跳过——没有归属人的事件没有通知对象）
     * @param type     类型常量（Notification.TYPE_*）
     * @param title    一句话标题
     * @param content  详情（可空；超 990 字符截断，与列宽 1000 留余量）
     * @param refType  跳转目标类型（可空）
     * @param refId    跳转目标 ID（可空）
     * @param dedupKey 去重键：同 (uid,type,dedupKey) 在 {@link #dedupWindowMin()} 窗口内且仍<b>未读</b>的，
     *                合并到已有那条（hitCount+1、刷新文案与跳转、置顶），而非新增行——同一工作流反复失败
     *                不会被刷屏。传 null = 不去重（如解析成功这类希望逐条可见的事件）。
     * @param refSub   二级跳转目标（工作流审批=runId；工具审批=approvalId），供前端直达可裁决位置。
     */
    public record NotifyCmd(String uid, String type, String title, String content, String refType,
                            String refId, String dedupKey, String refSub) {
        /** 不带去重键与二级跳转目标的 6 参构造。 */
        public NotifyCmd(String uid, String type, String title, String content, String refType, String refId) {
            this(uid, type, title, content, refType, refId, null, null);
        }
    }

    /**
     * 产生一条通知（旁路语义：内部全捕获，失败只记 WARN 不向上抛）。
     */
    public void create(NotifyCmd notify) {
        String uid = notify.uid();
        String type = notify.type();
        String title = notify.title();
        String content = notify.content();
        String refType = notify.refType();
        String refId = notify.refId();
        String dedupKey = notify.dedupKey();
        String refSub = notify.refSub();
        try {
            if (uid == null || uid.isBlank() || RequestUser.SYSTEM.equals(uid)) {
                log.debug("[NOTIFY] 跳过无归属通知 type={} title={}", type, title);
                return;
            }
            if (isMuted(uid, type)) {
                log.debug("[NOTIFY] 类型已静音（个人设置），跳过 type={} uid={} title={}", type, uid, title);
                return;
            }
            // 同类未读合并：窗口内有同 dedupKey 的未读通知 → 累加计数并刷新到最新，避免刷屏
            if (dedupKey != null && dedupWindowMin() > 0) {
                Notification exist = notificationMapper.selectOne(new LambdaQueryWrapper<Notification>()
                        .eq(Notification::getUid, uid)
                        .eq(Notification::getDedupKey, dedupKey)
                        .eq(Notification::getReadFlag, 0)
                        .orderByDesc(Notification::getCreateTime)
                        .last("LIMIT 1"));
                if (exist != null) {
                    exist.setHitCount((exist.getHitCount() == null ? 1 : exist.getHitCount()) + 1);
                    exist.setTitle(NotificationTextCleaner.clean(title, 190));
                    exist.setContent(NotificationTextCleaner.clean(content, 990));
                    exist.setRefType(refType);
                    exist.setRefId(refId);
                    exist.setRefSub(refSub);
                    exist.setCreateTime(LocalDateTime.now());
                    notificationMapper.updateById(exist);
                    log.info("[NOTIFY] 合并到已有通知 type={} uid={} dedup={} hit={} : {}",
                            type, uid, dedupKey, exist.getHitCount(), title);
                    return;
                }
            }
            Notification n = new Notification();
            n.setUid(uid);
            n.setType(type);
            n.setTitle(NotificationTextCleaner.clean(title, 190));
            n.setContent(NotificationTextCleaner.clean(content, 990));
            n.setRefType(refType);
            n.setRefId(refId);
            n.setRefSub(refSub);
            n.setDedupKey(dedupKey);
            n.setHitCount(1);
            n.setReadFlag(0);
            n.setCreateTime(LocalDateTime.now());
            notificationMapper.insert(n);
            log.info("[NOTIFY] {} -> {} : {}", type, uid, title);
            // 推送挂在「真的多了一条」之后：上面三种提前 return（无归属/已静音/去重合并）都不推——
            // 同一件事反复弹系统级通知，比不弹更打扰人
            webPush.push(uid, new WebPushNotifier.PushMsg(type, n.getTitle(), n.getContent(),
                    refType, refId, refSub, n.getId()));
            // 邮件外发：同样只在「真的多了一条」后判规则（合并/静音的重复事件不再打扰）
            mailDispatch.dispatch(n);
        } catch (Exception e) {
            log.warn("[NOTIFY] 通知落库失败（不影响主链路）type={} uid={} title={} err={}",
                    type, uid, title, e.getMessage());
        }
    }

    /** 去重窗口（分钟）：同 dedupKey 未读通知在此窗口内合并；≤0 关闭合并。默认 1 天 */
    private int dedupWindowMin() {
        return configService.getInt("notification.dedupWindow", 1440);
    }

    /** 该用户是否静音了此类型通知（个人设置 notification.mutedTypes 逗号列表；读取失败回落不过滤） */
    private boolean isMuted(String uid, String type) {
        try {
            UserConfig row = userConfigMapper.selectOne(new LambdaQueryWrapper<UserConfig>()
                    .eq(UserConfig::getUid, uid)
                    .eq(UserConfig::getConfigKey, MUTED_TYPES_KEY));
            if (row == null || row.getConfigValue() == null || row.getConfigValue().isBlank()){ return false; }
            for (String t : row.getConfigValue().split(",")) {
                if (t.trim().equals(type)){ return true; }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** 个人设置键：静音的通知类型（逗号分隔的类型常量） */
    public static final String MUTED_TYPES_KEY = "notification.mutedTypes";

    /** 读取该用户静音的类型列表（个人设置；空=不过滤） */
    public List<String> getMutedTypes(String uid) {
        if (uid == null || uid.isBlank()){ return List.of(); }
        try {
            UserConfig row = userConfigMapper.selectOne(new LambdaQueryWrapper<UserConfig>()
                    .eq(UserConfig::getUid, uid).eq(UserConfig::getConfigKey, MUTED_TYPES_KEY));
            if (row == null || row.getConfigValue() == null || row.getConfigValue().isBlank()){ return List.of(); }
            return Arrays.stream(row.getConfigValue().split(","))
                    .map(String::trim).filter(t -> !t.isBlank()).toList();
        } catch (Exception e) { return List.of(); }
    }

    /** 写入该用户静音的类型列表（去重/去空；空列表=清除该项=回落不过滤） */
    public void setMutedTypes(String uid, List<String> types) {
        if (uid == null || uid.isBlank()){ return; }
        String v = (types == null ? "" : types.stream()
                .filter(Objects::nonNull).map(String::trim).filter(t -> !t.isBlank())
                .distinct().collect(Collectors.joining(",")));
        try {
            UserConfig row = userConfigMapper.selectOne(new LambdaQueryWrapper<UserConfig>()
                    .eq(UserConfig::getUid, uid).eq(UserConfig::getConfigKey, MUTED_TYPES_KEY));
            if (v.isEmpty()) {
                if (row != null){ userConfigMapper.deleteById(row.getId()); }
                return;
            }
            if (row == null) {
                row = new UserConfig();
                row.setUid(uid);
                row.setConfigKey(MUTED_TYPES_KEY);
                row.setConfigValue(v);
                row.setUpdateTime(LocalDateTime.now());
                userConfigMapper.insert(row);
            } else {
                row.setConfigValue(v);
                row.setUpdateTime(LocalDateTime.now());
                userConfigMapper.updateById(row);
            }
        } catch (Exception e) {
            log.warn("[NOTIFY] 静音类型写入失败 uid={}: {}", uid, e.getMessage());
        }
    }

    /**
     * 给全部管理员级账号各发一条平台级预警（eval.decline 等：事件没有单一归属人，责任面是管理员）。
     * 同样是旁路语义：解析收件人失败/无管理员时静默跳过，绝不上抛。
     */
    public void createForAdmins(String type, String title, String content, String refType, String refId) {
        createForAdmins(new AdminNotice(type, title, content, refType, refId, null));
    }

    /**
     * 带合并键的管理员预警载荷。
     * <p>去重键由调用方给（如 {@code ops:checkup:disk}）；null = 不去重。
     */
    public record AdminNotice(String type, String title, String content, String refType, String refId,
                              String dedupKey) {
        /** 不带去重键的 5 参构造。 */
        public AdminNotice(String type, String title, String content, String refType, String refId) {
            this(type, title, content, refType, refId, null);
        }
    }

    /** 带合并键的管理员预警：同一巡检项反复失败时只累加未读那一行，避免把铃铛刷爆。 */
    public void createForAdmins(AdminNotice notice) {
        for (String uid : recipientResolver.adminUids(notice.type(), notice.title())) {
            create(new NotifyCmd(uid, notice.type(), notice.title(), notice.content(), notice.refType(),
                    notice.refId(), notice.dedupKey(), null));
        }
    }

    /**
     * 只发给平台级（superadmin）：这件事的责任面是「平台运营方」，不是各租户自己的管理员。
     * <p>典型是租户开通申请的批准提醒——租户管理员既看不到也不该批，发给他们只是噪音。
     */
    public void createForSuperadmins(String type, String title, String content, String refType, String refId) {
        for (String uid : recipientResolver.superadminUids(type, title)) {
            create(new NotifyCmd(uid, type, title, content, refType, refId));
        }
    }

    /** 列表/计数共用的基础筛选（按接收人 + 可选类型集合/仅未读/关键词） */
    private LambdaQueryWrapper<Notification> baseWrap(String uid, String type, List<String> types,
                                                      Boolean unreadOnly, String q) {
        LambdaQueryWrapper<Notification> w = new LambdaQueryWrapper<>();
        w.eq(Notification::getUid, uid);
        if (types != null && !types.isEmpty()) {
            w.in(Notification::getType, types);
        } else if (type != null && !type.isBlank()) {
            w.eq(Notification::getType, type);
        }
        if (Boolean.TRUE.equals(unreadOnly)){ w.eq(Notification::getReadFlag, 0); }
        if (q != null && !q.isBlank()) {
            String kw = q.trim();
            w.and(x -> x.like(Notification::getTitle, kw).or().like(Notification::getContent, kw));
        }
        return w;
    }

    /**
     * 通知列表查询条件。
     *
     * @param uid        接收人
     * @param limit      单页条数（默认 50，上限 {@value #LIST_MAX_LIMIT}）
     * @param type       单类型筛选（历史参数；types 非空时被忽略）
     * @param types      类型集合（可空；如「待处理」桶一次筛多个类型）
     * @param unreadOnly 仅未读（可空 = 全部）
     * @param q          关键词（标题/正文 LIKE；可空）
     * @param cursor     游标（已加载条数 offset；首屏传 0）
     */
    public record ListQuery(String uid, int limit, String type, List<String> types,
                            Boolean unreadOnly, String q, long cursor) {
    }

    /**
     * 某用户的通知列表（新→旧，支持类型集合/关键词/仅未读/游标分页）。
     *
     * @return {items, nextCursor, hasMore, total, unreadCount}；unreadCount 为该用户总未读（不受筛选影响）
     */
    public NotificationListVo list(ListQuery query) {
        String uid = query.uid();
        int limit = query.limit();
        String type = query.type();
        List<String> types = query.types();
        Boolean unreadOnly = query.unreadOnly();
        String q = query.q();
        long cursor = query.cursor();
        int n = Math.max(1, Math.min(limit <= 0 ? 50 : limit, LIST_MAX_LIMIT));
        // 多取 1 条判断是否还有下一页
        LambdaQueryWrapper<Notification> w = baseWrap(uid, type, types, unreadOnly, q);
        w.orderByDesc(Notification::getCreateTime).orderByDesc(Notification::getId);
        w.last("LIMIT " + (n + 1) + " OFFSET " + Math.max(0L, cursor));
        List<Notification> rows = notificationMapper.selectList(w);
        boolean hasMore = rows.size() > n;
        if (hasMore){ rows = rows.subList(0, n); }
        actionableEnricher.enrich(rows);
        long total = notificationMapper.selectCount(baseWrap(uid, type, types, unreadOnly, q));
        return new NotificationListVo(
                rows.stream().map(NotificationService::rowVo).toList(),
                hasMore ? (Math.max(0L, cursor) + n) : null,
                hasMore,
                total,
                unreadCount(uid));
    }

    /** 通知实体 → 视图（actionable 为空时不出现该键，与改造前一致）。 */
    private static NotificationRowVo rowVo(Notification n) {
        return new NotificationRowVo(
                n.getId(), n.getUid(), n.getType(), n.getTitle(), n.getContent(),
                n.getRefType(), n.getRefId(), n.getRefSub(), n.getHitCount(), n.getDedupKey(),
                n.getReadFlag(), n.getReadTime(), n.getCreateTime(), n.getActionable());
    }

    /** 各类型未读计数（铃铛/通知中心的筛选角标用）；返回 {类型: 未读数} */
    public Map<String, Long> countsByType(String uid) {
        actionableEnricher.autoReadResolvedPending(uid);
        Map<String, Long> out = new java.util.LinkedHashMap<>();
        List<Notification> rows = notificationMapper.selectList(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUid, uid).eq(Notification::getReadFlag, 0));
        for (Notification r : rows) {
            out.merge(r.getType(), 1L, Long::sum);
        }
        return out;
    }

    /** 删除指定通知（只删属于自己的；ids 为空返回 0） */
    public int delete(String uid, List<String> ids) {
        if (ids == null || ids.isEmpty()){ return 0; }
        return notificationMapper.delete(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUid, uid).in(Notification::getId, ids));
    }

    /** 清空通知：scope=read 仅清已读；scope=all 清全部（都只清自己的） */
    public int clear(String uid, String scope) {
        LambdaQueryWrapper<Notification> w = new LambdaQueryWrapper<Notification>().eq(Notification::getUid, uid);
        if ("read".equalsIgnoreCase(scope)){ w.eq(Notification::getReadFlag, 1); }
        return notificationMapper.delete(w);
    }

    /** 未读数（铃铛 Badge 轮询用；只数自己的） */
    public long unreadCount(String uid) {
        actionableEnricher.autoReadResolvedPending(uid);
        return notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUid, uid)
                .eq(Notification::getReadFlag, 0));
    }

    /** 标记已读（ids 内属于自己的才生效——update 带(uid, in ids) 双条件，别人的 id 传进来也不动） */
    public int markRead(String uid, List<String> ids) {
        if (ids == null || ids.isEmpty()){ return 0; }
        return notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUid, uid)
                .eq(Notification::getReadFlag, 0)
                .in(Notification::getId, ids)
                .set(Notification::getReadFlag, 1)
                .set(Notification::getReadTime, LocalDateTime.now()));
    }

    /** 全部已读（只动自己的未读） */
    public int markAllRead(String uid) {
        return notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUid, uid)
                .eq(Notification::getReadFlag, 0)
                .set(Notification::getReadFlag, 1)
                .set(Notification::getReadTime, LocalDateTime.now()));
    }

    /** 标记未读（只把属于自己的已读改回未读；用于「稍后再看」） */
    public int markUnread(String uid, List<String> ids) {
        if (ids == null || ids.isEmpty()){ return 0; }
        return notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUid, uid)
                .eq(Notification::getReadFlag, 1)
                .in(Notification::getId, ids)
                .set(Notification::getReadFlag, 0)
                .set(Notification::getReadTime, null));
    }

    /**
     * 超期清理（ScheduleCenter 周期调用）：按产生时间物理删除，不区分已读未读——
     * 通知指向的解析任务/运行记录本身也有保留期，通知活得比它们久没有意义。
     *
     * @return 删除条数
     */
    public int cleanupExpired(int retentionDays) {
        // ≤0 = 不清理：Math.max(1, days) 会把「永不清理」跑成「1 天后删光」
        if (retentionDays <= 0){ return 0; }
        LocalDateTime threshold = LocalDateTime.now().minusDays(retentionDays);
        return notificationMapper.delete(new LambdaQueryWrapper<Notification>()
                .lt(Notification::getCreateTime, threshold));
    }
}
