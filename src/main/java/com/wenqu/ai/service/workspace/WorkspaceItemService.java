package com.wenqu.ai.service.workspace;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.WorkspaceItemMapper;
import com.wenqu.ai.model.WorkspaceItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 工作区事项清单（C2）：记下 → 去聊 → 勾掉的最短闭环。
 * <p>只做归属与状态，不做权限模型；工作区不是权限边界（与 {@link WorkspaceService} 同口径）。
 * 状态不接受自动推断，调用方只能在用户动作后显式改。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceItemService {

    private static final int MAX_TITLE = 200;
    private static final int MAX_NOTE = 4000;
    private static final Set<String> STATUSES = Set.of(
            WorkspaceItem.STATUS_OPEN, WorkspaceItem.STATUS_DOING, WorkspaceItem.STATUS_DONE);

    private final WorkspaceItemMapper itemMapper;
    private final WorkspaceService projectService;

    public List<WorkspaceItem> list(String uid, String workspaceId) {
        ownedWorkspace(uid, workspaceId);
        List<WorkspaceItem> list = itemMapper.selectList(new LambdaQueryWrapper<WorkspaceItem>()
                .eq(WorkspaceItem::getWorkspaceId, workspaceId)
                .eq(WorkspaceItem::getUid, uid)
                .orderByAsc(WorkspaceItem::getSortNo)
                .orderByAsc(WorkspaceItem::getCreateTime));
        return list == null ? List.of() : list;
    }

    public WorkspaceItem create(String uid, String workspaceId, String title, String note, String sessionId) {
        ownedWorkspace(uid, workspaceId);
        String t = trimTitle(title);
        WorkspaceItem item = new WorkspaceItem();
        item.setId(java.util.UUID.randomUUID().toString().replace("-", ""));
        item.setUid(uid);
        item.setWorkspaceId(workspaceId);
        item.setTitle(t);
        item.setNote(trimNote(note));
        item.setStatus(WorkspaceItem.STATUS_OPEN);
        item.setSessionId(blankToNull(sessionId));
        item.setSortNo(nextSort(uid, workspaceId));
        item.setCreateTime(LocalDateTime.now());
        item.setUpdateTime(LocalDateTime.now());
        itemMapper.insert(item);
        return item;
    }

    /** 更新事项的参数包（传才改）。 */
    public record UpdateCmd(String title, String note, String status, String sessionId) {
    }

    /**
     * 更新事项：传才改。状态只接受 open/doing/done，非法值报可读错误而不是静默丢弃。
     */
    public WorkspaceItem update(String uid, String workspaceId, String itemId, UpdateCmd cmd) {
        String title = cmd.title();
        String note = cmd.note();
        String status = cmd.status();
        String sessionId = cmd.sessionId();
        ownedWorkspace(uid, workspaceId);
        WorkspaceItem item = ownedItem(uid, workspaceId, itemId);
        LambdaUpdateWrapper<WorkspaceItem> w = new LambdaUpdateWrapper<WorkspaceItem>()
                .eq(WorkspaceItem::getId, item.getId())
                .eq(WorkspaceItem::getWorkspaceId, workspaceId)
                .eq(WorkspaceItem::getUid, uid);
        if (title != null){ w.set(WorkspaceItem::getTitle, trimTitle(title)); }
        if (note != null){ w.set(WorkspaceItem::getNote, trimNote(note)); }
        if (status != null) {
            String s = status.trim().toLowerCase();
            if (!STATUSES.contains(s)){ throw new IllegalArgumentException("状态只能是 open / doing / done"); }
            w.set(WorkspaceItem::getStatus, s);
        }
        if (sessionId != null){ w.set(WorkspaceItem::getSessionId, blankToNull(sessionId)); }
        w.set(WorkspaceItem::getUpdateTime, LocalDateTime.now());
        itemMapper.update(null, w);
        return ownedItem(uid, workspaceId, itemId);
    }

    public void delete(String uid, String workspaceId, String itemId) {
        ownedWorkspace(uid, workspaceId);
        WorkspaceItem item = ownedItem(uid, workspaceId, itemId);
        itemMapper.deleteById(item.getId());
    }

    /**
     * 模板复制（D）：把源工作区的事项清单抄到新工作区，状态一律回到 open——
     * 模板是「开始一个新场子」，不该把上一场的完成态带过来。
     */
    public int copyItems(String uid, String fromWorkspaceId, String toWorkspaceId) {
        List<WorkspaceItem> source = list(uid, fromWorkspaceId);
        int n = 0;
        for (WorkspaceItem s : source) {
            WorkspaceItem item = new WorkspaceItem();
            item.setId(java.util.UUID.randomUUID().toString().replace("-", ""));
            item.setUid(uid);
            item.setWorkspaceId(toWorkspaceId);
            item.setTitle(s.getTitle());
            item.setNote(s.getNote());
            item.setStatus(WorkspaceItem.STATUS_OPEN);
            item.setSessionId(null);
            item.setSortNo(s.getSortNo() == null ? n : s.getSortNo());
            item.setCreateTime(LocalDateTime.now());
            item.setUpdateTime(LocalDateTime.now());
            itemMapper.insert(item);
            n++;
        }
        log.info("[WORKSPACE-ITEM] 模板复制事项 uid={} from={} to={} 数量={}", uid, fromWorkspaceId, toWorkspaceId, n);
        return n;
    }

    private int nextSort(String uid, String workspaceId) {
        Long count = itemMapper.selectCount(new LambdaQueryWrapper<WorkspaceItem>()
                .eq(WorkspaceItem::getWorkspaceId, workspaceId)
                .eq(WorkspaceItem::getUid, uid));
        return count == null ? 0 : count.intValue();
    }

    private void ownedWorkspace(String uid, String workspaceId) {
        if (projectService.ownedOrNull(uid, workspaceId) == null) {
            throw new IllegalArgumentException("工作区不存在或不属于你：" + workspaceId);
        }
    }

    private WorkspaceItem ownedItem(String uid, String workspaceId, String itemId) {
        WorkspaceItem item = itemId == null || itemId.isBlank() ? null : itemMapper.selectById(itemId);
        if (item == null || !workspaceId.equals(item.getWorkspaceId())
                || !uid.equals(item.getUid())) {
            throw new IllegalArgumentException("事项不存在或不属于这个工作区");
        }
        return item;
    }

    private static String trimTitle(String title) {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()){ throw new IllegalArgumentException("事项标题不能为空"); }
        if (t.length() > MAX_TITLE){ throw new IllegalArgumentException("事项标题过长（最多 " + MAX_TITLE + " 字）"); }
        return t;
    }

    private static String trimNote(String note) {
        if (note == null){ return null; }
        String n = note.trim();
        if (n.isEmpty()){ return null; }
        if (n.length() > MAX_NOTE){ throw new IllegalArgumentException("事项说明过长（最多 " + MAX_NOTE + " 字）"); }
        return n;
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isBlank() ? null : s.trim();
    }
}
