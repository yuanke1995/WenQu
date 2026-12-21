package com.wenqu.ai.service.session;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 消息的分支/版本与单条消息维护（从 {@link SessionService} 抽出）。
 *
 * <p>模型：线性存储 + 版本组。每个版本的代表消息（编辑分支=新用户消息；重新生成分支=新回答）
 * 挂 variantGroup 组键，同组代表按 sequence 排序即版本序列，deleted=0 的是当前激活版本。
 * 被替换时把当时的可见尾部消息 ID 快照进 variant_tail——切回时按快照精确恢复整条分支
 * （嵌套子分支一并还原）。软删行在撤销窗口内可恢复，sessionRetentionDays 到期物理清理，
 * 清理后切换恢复 0 条=「已过保留期」，与按组删除/撤销同一兜底。
 *
 * <p>拆出来的理由：这一族操作共享同一套「快照—软删—恢复」顺序敏感逻辑，和会话增删查改混在
 * 一个类里时，任何一处顺序改错都要读完整类才看得出来；独立成类后顺序约束只在这里成立。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionBranchService {

    private final SessionMapper sessionMapper;
    private final MessageMapper messageMapper;
    private final RedisUtil redisUtil;

    /** 失败原因落库的原文上限：这一句是给用户看的，不是异常栈（工作流那条会带 run.error 全文） */
    private static final int FAIL_MSG_MAX = 2000;

    // ==================== 单条消息维护 ====================

    /**
     * 软删单条消息（重新生成本轮回答时替换旧回答用）。
     * <p>不删的后果：历史里同一问题会留下两条答案（新的那条是重新生成的结果），刷新后用户看到重复回答。
     * 软删保留在撤销窗口内可恢复（与按组删除同一口径）。
     */
    public void deleteMessage(String messageId) {
        if (messageId == null || messageId.isBlank()){ return; }
        try {
            messageMapper.deleteById(messageId);
        } catch (Exception e) {
            // 删不掉只影响"历史去重"，不该拖垮本次落库；但必须留痕（历史会出现两条答案）
            log.warn("[FAIL-LOUD] 旧回答消息软删失败（历史将保留两条答案）: id={} - {}", messageId, e.getMessage());
        }
    }

    /**
     * 按 ID 查单条消息，且必须属于指定会话（# 历史引用的取数入口）。
     * 不存在 / 跨会话 / 已软删 一律返回 null——调用方（控制器同步段）据此 fail-loud，
     * 不静默忽略：用户显式引用了一条消息却没生效，比报错更糟。
     * 内容一律以库为准，客户端传的任何文本不采信。
     */
    public Message findMessageInSession(String sessionId, String messageId) {
        if (sessionId == null || sessionId.isBlank()
                || messageId == null || messageId.isBlank()) { return null; }
        return messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                .eq(Message::getId, messageId)
                .eq(Message::getSessionId, sessionId)
                .last("LIMIT 1"));
    }

    /** 设置消息的分支版本组标记（appendMessage 不为此扩参：新代表落库返回 ID 后补挂组） */
    public void setMessageVariant(String messageId, String group) {
        if (messageId == null || messageId.isBlank() || group == null || group.isBlank()){ return; }
        try {
            messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                    .eq(Message::getId, messageId)
                    .set(Message::getVariantGroup, group));
        } catch (Exception e) {
            // 标记写不进去只影响「刷新后还能不能看到这版切换器」，不阻断本轮落库，留痕即可
            log.warn("[BRANCH] 版本组标记写入失败 (messageId={}): {}", messageId, e.getMessage());
        }
    }

    /**
     * 本轮降级事件补写到回答消息行（没降级就不写）。
     * <p>主链路的降级已随 {@code MessageWrite.degradationsJson} 在同一次 INSERT 落库，
     * 这里只剩工作流那条路还在用——补的是「只在流里活一次」那半只钥匙：降级条此前只随 done
     * 事件下发，刷新/切会话后整块消失，用户当时看见「本轮没咨询成其他助手」，
     * 回头看不见就成了没发生过，与设置页不许有假开关是同一条底线。
     */
    public void persistDegradations(String messageId, List<Map<String, String>> degradations) {
        if (messageId == null || messageId.isBlank() || degradations == null || degradations.isEmpty()){ return; }
        saveMessageDegradations(messageId, JSON.toJSONString(degradations));
    }

    public void saveMessageDegradations(String messageId, String degradationsJson) {
        if (messageId == null || messageId.isBlank()
                || degradationsJson == null || degradationsJson.isBlank()
                || "[]".equals(degradationsJson)) {
            return;
        }
        try {
            messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                    .eq(Message::getId, messageId)
                    .set(Message::getDegradations, degradationsJson));
        } catch (Exception e) {
            // 写不进去只影响「刷新后还能不能看到这轮的降级条」，不阻断问答收尾，留痕即可
            log.warn("[DEGRADATION] 降级事件落库失败 (messageId={}): {}", messageId, e.getMessage());
        }
    }

    /**
     * 本轮失败原因补写：挂在<b>本轮最后一行</b>上——跑出了半截回答就挂回答，什么都没产出就挂在那一问上。
     * <p>补的是「只随流下发一次」那半只钥匙：error 帧当场看得见，刷新一次连「这一轮断过」这件事
     * 都读不出来，用户面对的是一轮凭空消失的回答（与 {@code warn_msg}、{@code degradations} 同一个错法）。
     * <p>时机由调用方保证：必须在收尾时调，那时本轮的 assistant 行该落的已经落了——早一步判会把
     * 失败挂到提问上，界面上就成了「错误卡在问下面、半截回答在它上面」的错位。
     * <p>写不进去只影响「刷新后还能不能看到这轮为什么失败」，不阻断问答收尾，留痕即可。
     */
    public void saveTurnFailure(String sessionId, String turnId, String message) {
        if (sessionId == null || sessionId.isBlank() || message == null || message.isBlank()){ return; }
        String text = message.length() > FAIL_MSG_MAX ? message.substring(0, FAIL_MSG_MAX) + "…" : message;
        try {
            Message row = turnId == null || turnId.isBlank()
                    ? null : messageMapper.selectLastOfTurn(sessionId, turnId);
            // 本轮一行都没有（提问在更早的提交里没落库）：退回最后一问，别把失败原因丢掉
            if (row == null){ row = messageMapper.selectLastUserMessage(sessionId); }
            if (row == null) {
                log.warn("[FAIL] 本轮没有可挂失败原因的消息行: session={} turn={}", sessionId, turnId);
                return;
            }
            messageMapper.updateFailMsg(row.getId(), text);
        } catch (Exception e) {
            log.warn("[FAIL] 失败原因落库失败 (session={} turn={}): {}", sessionId, turnId, e.getMessage());
        }
    }

    /**
     * 把一条刚落库的用户提问标记为「目标指令回声」（值＝目标 id）。
     * <p>先按常规写口把正文落进去、再补这一列的形状：这一列挂在<b>用户消息</b>上，
     * 而提问落库在控制器同步段、与目标登记并发，等不到 MessageWrite 的扩展窗口。
     * <p>失败只告警：目标本身已经成立，回声只是对话里的一行留痕。
     */
    public void markGoalCommand(String messageId, String goalId) {
        if (messageId == null || messageId.isBlank() || goalId == null || goalId.isBlank()){ return; }
        try {
            messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                    .eq(Message::getId, messageId)
                    .set(Message::getGoalCommand, goalId));
        } catch (Exception e) {
            log.warn("[GOAL] 目标指令回声标记失败 (messageId={}): {}", messageId, e.getMessage());
        }
    }

    // ==================== 分支手术 ====================

    /**
     * 编辑重发的分支手术（控制器同步段调用，先于本轮问答执行，fail-loud）：
     * 被编辑的用户消息及其后的整段可见分支软删让位（旧分支整体留档），并留下版本组键与尾部快照；
     * 返回的组键贯穿本轮挂到新用户消息上，与旧消息构成可切换的版本序列。
     *
     * @return 版本组键（新用户消息落库后 setMessageVariant 用）
     */
    public String prepareEditBranch(String sessionId, String editMessageId) {
        Message target = messageMapper.selectById(editMessageId);
        if (target == null || !sessionId.equals(target.getSessionId())) {
            throw new BizException(404, "被编辑的消息不存在或不属于当前会话");
        }
        if (!"user".equals(target.getRole())) {
            throw new BizException(400, "只能编辑用户消息");
        }
        String group = target.getVariantGroup() == null || target.getVariantGroup().isBlank()
                ? UUID.randomUUID().toString().replace("-", "") : target.getVariantGroup();
        List<String> tailIds = visibleTailIds(sessionId, target.getSequence());
        // 快照写在软删前：软删行的更新走自定义 SQL（@TableLogic 会把逻辑删 update 的 WHERE 过滤掉已删行）
        messageMapper.updateVariantById(editMessageId, group, JSON.toJSONString(tailIds));
        softDeleteIds(tailIds);
        syncCountBestEffort(sessionId);
        clearCache(sessionId);
        return group;
    }

    /**
     * 重新生成的分支手术（回答落库闸内调用）：
     * 旧回答软删让位并登记组键/尾部快照；新回答落库后 setMessageVariant 挂同一组，
     * 重新生成的多版本由此跨刷新留存。旧消息缺失/已删只记日志不阻断新回答落库。
     *
     * @return 版本组键（null=旧消息不可定位，仅跳过分组，此时软删失败会留下两条答案）
     */
    public String beginAnswerReplace(String oldMessageId) {
        Message old = messageMapper.selectById(oldMessageId);
        if (old == null) {
            log.warn("[FAIL-LOUD] 旧回答消息软删失败（历史将保留两条答案）: id={} - 消息不存在", oldMessageId);
            return null;
        }
        String group = old.getVariantGroup() == null || old.getVariantGroup().isBlank()
                ? UUID.randomUUID().toString().replace("-", "") : old.getVariantGroup();
        List<String> tailIds = visibleTailIds(old.getSessionId(), old.getSequence());
        messageMapper.updateVariantById(oldMessageId, group, JSON.toJSONString(tailIds));
        softDeleteIds(tailIds);
        clearCache(old.getSessionId());
        return group;
    }

    /**
     * 分支切换：当前激活版本整体软删（留尾部快照），按目标版本的快照恢复旧分支。
     *
     * @param messageId 当前可见的版本代表消息 ID（编辑分支=用户消息；重新生成分支=回答消息）
     * @param delta     版本序列偏移（±1；越界=0 条，前端按 variantIndex/variantCount 禁用箭头）
     * @return 恢复的消息条数（0=已是边界版本）
     */
    public int switchVariant(String sessionId, String messageId, int delta) {
        if (delta == 0){ return 0; }
        Message active = requireVariantMember(sessionId, messageId);
        String group = active.getVariantGroup();
        List<Message> reps = membersOf(sessionId, group);
        int idx = indexOf(reps, messageId);
        if (idx < 0) {
            throw new BizException(404, "版本定位失败，请刷新后重试");
        }
        int ti = idx + delta;
        if (ti < 0 || ti >= reps.size()){ return 0; }
        Message target = reps.get(ti);
        List<String> restoreIds = requireRestorable(target);
        // 顺序敏感：先快照当前激活分支（此刻可见集合还干净），再恢复目标分支，最后按快照软删当前分支。
        // 软删按 ID 精确操作与序号无关，恢复进来的旧分支行不会被误删
        List<String> activeTailIds = visibleTailIds(sessionId, active.getSequence());
        messageMapper.updateVariantById(active.getId(), group, JSON.toJSONString(activeTailIds));
        int restored = restoreAll(restoreIds);
        if (restored == 0) {
            throw new BizException(410, "旧版本已过保留期，无法切换");
        }
        softDeleteIds(activeTailIds);
        syncCountBestEffort(sessionId);
        clearCache(sessionId);
        return restored;
    }

    /** 当前可见的版本代表消息：必须属于本会话且挂着版本组。 */
    private Message requireVariantMember(String sessionId, String messageId) {
        Message active = messageMapper.selectById(messageId);
        if (active == null || !sessionId.equals(active.getSessionId())) {
            throw new BizException(404, "消息不存在或不属于当前会话");
        }
        if (active.getVariantGroup() == null || active.getVariantGroup().isBlank()) {
            throw new BizException(400, "该消息没有可切换的历史版本");
        }
        return active;
    }

    /** 组内代表按序号升序即版本序列（含已软删的历史版本）。 */
    private List<Message> membersOf(String sessionId, String group) {
        return messageMapper.selectVariantMessages(sessionId).stream()
                .filter(m -> group.equals(m.getVariantGroup()))
                .toList();
    }

    private static int indexOf(List<Message> reps, String messageId) {
        for (int i = 0; i < reps.size(); i++) {
            if (messageId.equals(reps.get(i).getId())){ return i; }
        }
        return -1;
    }

    /**
     * 目标版本的尾部快照：恢复成员必须完整在库（未被 retention 物理清理），缺任何一个都按
     * 「已过保留期」拒绝——不做部分恢复，半新半旧的拼接分支比切换失败更糟。
     */
    private List<String> requireRestorable(Message target) {
        List<String> restoreIds = parseTailIds(target.getVariantTail());
        if (restoreIds.isEmpty()
                || !messageMapper.selectExistingIdsIncludingDeleted(restoreIds).containsAll(restoreIds)) {
            throw new BizException(410, "旧版本已过保留期，无法切换");
        }
        return restoreIds;
    }

    private int restoreAll(List<String> ids) {
        int restored = 0;
        for (String id : ids) {
            restored += messageMapper.restoreById(id);
        }
        return restored;
    }

    /**
     * 历史回填分支版本信息：对带版本组的可见消息补 variantCount（组内版本总数）与
     * variantIndex（按序号排位的当前版本序号，1 起）——前端 ‹ n/N › 切换器的数据源。
     * 一次轻量查询（仅带组标记的行），无分组消息的存量会话零开销。
     */
    public void attachVariantInfo(String sessionId, List<Map<String, Object>> history) {
        if (history == null || history.isEmpty()
                || sessionId == null || sessionId.isBlank()) { return; }
        try {
            List<Message> variants = messageMapper.selectVariantMessages(sessionId);
            if (variants.isEmpty()){ return; }
            Map<String, List<Message>> byGroup = new LinkedHashMap<>();
            for (Message m : variants) {
                if (m.getVariantGroup() != null && !m.getVariantGroup().isBlank()) {
                    byGroup.computeIfAbsent(m.getVariantGroup(), k -> new ArrayList<>()).add(m);
                }
            }
            for (Map<String, Object> msg : history) {
                Object mid = msg.get("messageId");
                if (mid == null){ continue; }
                for (Map.Entry<String, List<Message>> e : byGroup.entrySet()) {
                    List<Message> reps = e.getValue();
                    for (int i = 0; i < reps.size(); i++) {
                        if (String.valueOf(mid).equals(reps.get(i).getId())) {
                            msg.put("variantGroup", e.getKey());
                            msg.put("variantCount", reps.size());
                            msg.put("variantIndex", i + 1);
                            break;
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[BRANCH] 历史版本信息回填失败 (session={}): {}", sessionId, e.getMessage());
        }
    }

    // ==================== 按轮删除 / 撤销 ====================

    /**
     * 删除一轮对话（对话组）：指定回答（assistant）消息 ID，连同其前面的用户问题一起软删除。
     * 序号约定：同轮用户问题 seq=k、回答 seq=k+1 连续；按 seq-1+role=user 精确配对防误删。
     * 同步：会话消息计数递减（best-effort）+ Redis 兜底缓存失效（下次读回退 MySQL）。
     *
     * @return 实际删除条数
     */
    public int deleteRound(String sessionId, String assistantMessageId) {
        Message assistant = messageMapper.selectById(assistantMessageId);
        if (assistant == null || !sessionId.equals(assistant.getSessionId())){ return 0; }
        List<String> ids = new ArrayList<>();
        ids.add(assistant.getId());
        Message userMsg = messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                .eq(Message::getSessionId, sessionId)
                .eq(Message::getSequence, assistant.getSequence() - 1)
                .eq(Message::getRole, "user")
                .last("LIMIT 1"));
        if (userMsg != null){ ids.add(userMsg.getId()); }
        int deleted = 0;
        for (String id : ids) {
            deleted += messageMapper.deleteById(id); // @TableLogic 软删除
        }
        // 会话消息计数递减（best-effort，仅影响侧边栏展示）
        try {
            Session session = sessionMapper.selectById(sessionId);
            if (session != null && session.getMessageCount() != null) {
                Session upd = new Session();
                upd.setId(sessionId);
                upd.setMessageCount(Math.max(0, session.getMessageCount() - ids.size()));
                sessionMapper.updateById(upd);
            }
        } catch (Exception ignored) {
            // 计数只是侧栏展示口径，写不进去不影响删除结果
        }
        clearCache(sessionId);
        return deleted;
    }

    /**
     * 撤销删除一轮对话：按回答消息 ID 恢复该轮（回答 + 同组用户问题）。
     * 自定义 SQL 绕过 @TableLogic 定位/恢复已软删消息；同步计数加回 + Redis 失效。
     *
     * @return 实际恢复条数（消息可能已被物理清理，恢复 0 条时前端提示已过撤销期）
     */
    public int undoDeleteRound(String sessionId, String assistantMessageId) {
        Message assistant = messageMapper.selectByIdIgnoreDeleted(assistantMessageId);
        if (assistant == null || !sessionId.equals(assistant.getSessionId())){ return 0; }
        // 已处于未删除状态 = 撤销已被执行过（重复撤销防御，防计数重复加回）
        if (assistant.getDeleted() == null || assistant.getDeleted() == 0){ return 0; }
        int restored = messageMapper.restoreById(assistant.getId());
        Message userMsg = messageMapper.selectBySeqIgnoreDeleted(sessionId,
                assistant.getSequence() - 1, "user");
        if (userMsg != null) {
            restored += messageMapper.restoreById(userMsg.getId());
        }
        // 计数加回（best-effort）
        try {
            Session session = sessionMapper.selectById(sessionId);
            if (session != null) {
                Session upd = new Session();
                upd.setId(sessionId);
                int base = session.getMessageCount() == null ? 0 : session.getMessageCount();
                upd.setMessageCount(base + (userMsg != null ? 2 : 1));
                sessionMapper.updateById(upd);
            }
        } catch (Exception ignored) {
            // 计数只是侧栏展示口径，写不进去不影响恢复结果
        }
        clearCache(sessionId);
        return restored;
    }

    // ==================== 私有：快照与计数 ====================

    /** 会话内 seq &gt;= fromSeq 的可见消息 ID（升序）——分支尾部快照的取数口径 */
    private List<String> visibleTailIds(String sessionId, int fromSeq) {
        return messageMapper.selectList(new LambdaQueryWrapper<Message>()
                        .eq(Message::getSessionId, sessionId)
                        .ge(Message::getSequence, fromSeq)
                        .orderByAsc(Message::getSequence))
                .stream().map(Message::getId).toList();
    }

    /** 按 ID 精确软删一批消息；删不齐留痕（历史可能出现两条并存的回答，与旧口径一致不阻断） */
    private void softDeleteIds(List<String> ids) {
        if (ids == null || ids.isEmpty()){ return; }
        int n = messageMapper.update(null, new LambdaUpdateWrapper<Message>()
                .in(Message::getId, ids)
                .set(Message::getDeleted, 1));
        if (n < ids.size()) {
            log.warn("[FAIL-LOUD] 分支软删不完整 ({}/{}): 历史可能出现并存分支", n, ids.size());
        }
    }

    /** 会话消息计数同步（best-effort，仅侧栏展示口径）：取物理最大序号，分支恢复/让位后不缩水 */
    private void syncCountBestEffort(String sessionId) {
        try {
            Session upd = new Session();
            upd.setId(sessionId);
            upd.setMessageCount(messageMapper.maxSequencePhysical(sessionId));
            sessionMapper.updateById(upd);
        } catch (Exception ignored) {
            // 计数只是侧栏展示口径，写不进去不影响分支结果
        }
    }

    /** 尾部快照 JSON → 消息 ID 列表（脏数据按空处理，切换接口据此报「已过保留期」） */
    private List<String> parseTailIds(String tailJson) {
        if (tailJson == null || tailJson.isBlank()){ return List.of(); }
        try {
            List<String> ids = JSON.parseArray(tailJson, String.class);
            return ids == null ? List.of()
                    : ids.stream().filter(s -> s != null && !s.isBlank()).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 分支手术改了可见集合：会话运行态缓存失效，下次读回退 MySQL */
    private void clearCache(String sessionId) {
        redisUtil.deleteObject(SessionCacheKeys.of(sessionId));
    }
}
