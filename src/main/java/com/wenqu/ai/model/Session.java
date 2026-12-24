package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * AI 会话表实体
 *
 * @author yuanke
 */
@Data
@TableName("c_ai_session")
public class Session {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    /** 归属用户（登录用户 uid；system=无真实用户身份） */
    private String userId;

    /** 会话标题（取自首条用户问题前50字） */
    private String title;

    /** 消息条数 */
    private Integer messageCount;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;

    /** 是否已归档: 0=否, 1=是（归档后不进会话主列表，到个人设置「归档管理」找回） */
    private Integer archived;

    /** 归档时间（恢复时清空；NULL=未归档） */
    private LocalDateTime archivedTime;

    /** 是否置顶: 0=否,1=是 */
    private Integer isPinned;

    /** 是否收藏: 0=否,1=是 */
    private Integer isFavorite;

    /**
     * 最近一次作答的智能体（每轮按请求重新解析，这里只留一份给列表回显、
     * 分享页按智能体列会话与访客会话回收用）。
     * NULL=尚未绑定（新会话未发过消息），空串=已决定不绑定智能体（走全局配置），有值=已锁定。
     * 锁定后本会话所有轮次都用它，人设/知识库/工具集全程一致（切换智能体 = 新会话）。
     */
    private String agentId;

    /** 绑定时的智能体名称快照（智能体改名/删除后会话仍可展示原名称） */
    private String agentName;

    /**
     * 会话当前生效的模型引用（providerId/modelId 或遗留模型名）。两处来路：
     * 聊天页手动切换时写入（updateModel）；每轮解析出可用模型后由后端补记一份
     * （recordTurnModel，兼作"上一轮实际生效"的回显源）。
     * NULL=尚未用过任何模型（新会话未发过消息）。后续轮次以这里存的值优先于个人默认，
     * 所以个人默认的改动只影响新会话；清除覆盖（置 NULL）后下一轮改跟个人默认并再次补记。
     */
    private String model;

    /** 滚动历史摘要（上下文压缩：更早轮次压缩后的摘要，注入 prompt 的「早期对话摘要」段；NULL=未压缩过） */
    private String historySummary;

    /** 摘要已覆盖的最大消息 sequence（该序号及更早的原样历史已被摘要吸收，压缩时增量合并） */
    private Long summaryUntilSeq;

    /**
     * 会话当前任务清单（JSON：{@code {turnId,items:[{content,status}],updatedAt}}）。
     * <p>整表覆盖、只留最新一份：清单表达的是"现在还剩几步"，不是历史；历次写入由
     * {@code c_ai_session_event} 的 todo 事件留痕。NULL=本会话没有清单。
     */
    private String todos;

    /**
     * 会话种类：chat=用户对话；temp=平台内部临时会话（子智能体分支、工作流节点，跑完即删）；
     * team=智能体团队的持久成员会话（可恢复、可被消息唤醒，不进普通会话列表）。
     * <p>temp 必须与用户会话分开：它挂在<b>真实用户</b>名下（分支要按调用者的权限跑检索、
     * 产物也要收养进父会话），但它是平台自己派出来的一轮，不是用户开的对话。
     * 见 {@link com.wenqu.ai.service.session.SessionService#KIND_TEMP} 与 {@link com.wenqu.ai.service.session.SessionService#KIND_TEAM}。
     */
    private String kind;

    // ============ 智能体团队（会话级开关，不做系统配置） ============

    /** 会话级团队开关：1=本会话开启智能体团队（仅根会话有意义，成员恒为 0）；0=关闭。 */
    private Integer teamEnabled;

    /** 团队开启时输入框是否展示团队 chip：1=显式开启（/team、面板）；0=聊天意图门静默开启。 */
    private Integer teamChip;

    /** 所属团队根会话 id（父子传递；根会话自身为 NULL）。 */
    private String rootSessionId;

    /** 直接创建者会话 id（成员树边；根会话自身为 NULL）。 */
    private String parentSessionId;

    /** 团队内模型可见名（短名或 slash 全路径）；仅 kind=team 有值。 */
    private String memberName;

    /** 成员在线快照：IDLE/RUNNING/WAITING/STOPPED/OFFLINE；仅 kind=team 有值。 */
    private String memberState;

    /** 团队成员已读消息的事件游标（c_ai_session_event.id）；避免未读消息重复注入。 */
    private Long lastReadEventId;

    /**
     * 所属工作区（{@code c_ai_workspace.id}）。
     * <p><b>始终非空</b>：每用户一个 conversation 工作区（快速对话）或一个 project 工作区；
     * 会话不再有「没挂工作区」状态（旧的 {@code workspace_id NULL} 已随全量重构退役）。
     * <p><b>不是权限边界</b>：只做归属与过滤，检索可见性判定不读它。
     * <p>会话与工作区是**多对一**：一个工作区下可以有很多次对话。
     */
    @TableField("workspace_id")
    private String workspaceId;

    /**
     * 会话级权限档位：research=仅可查看 / standard=工作区内修改 / autonomous=完全权限。
     *
     * <p><b>为什么档位要落在会话上</b>：同一个工作区里，「让它在目录里改代码」和「只让它看资料别动文件」
     * 是两种活，按智能体级配置一刀切会让用户每换一种活就去改智能体（还会影响别的会话）。
     * 会话级覆盖是 DSH 的形状：permission/preset 是会话事件，选择器就在输入框旁边。
     *
     * <p>NULL=没在这个会话里选过 → 跟随智能体档位；
     * 游客会话无论选什么都按只读档执行（见 {@code PermissionPolicyResolver}）。
     */
    private String permissionPreset;

    /**
     * 会话级知识库检索开关：{@code NULL}=跟随智能体；{@code 1}=本会话关闭检索（不挂知识工具）。
     * <p>会话覆盖 > 智能体：连内置「问渠」也能被这一层关掉（它的 knowledgeDisabled 不参与判定）。
     */
    private Integer knowledgeDisabled;

    /**
     * <b>已钉住的本机工作区绑定</b>：{@code local}=本机会话目录，NULL=还没钉住。
     * <p><b>这里不存 {@code cloud}</b>：{@code cloud} 是每轮由执行器在线状态派生的瞬时后端
     * （见 {@link com.wenqu.ai.service.session.SessionWorkspaceService#resolve}），执行器离线只是本轮回退，
     * 不是改绑。落库 cloud / 清空 wsRoot 会让改名后的会话在新目录里找不到旧文件
     * （目录名含标题 slug，见 {@code dirNameOf}）。
     * <p>显式工作区（用户建的 selectable）不看这一列，仍走工作区自己的执行器目录。
     */
    private String wsBackend;

    /** 本机绑定的执行器 id（c_ai_executor.id）；未钉住为 NULL。 */
    private String wsExecutorId;

    /** 本机绑定的会话目录（执行器上的绝对路径），首次使用时创建；未钉住为 NULL。
     *  <p>一次钉住后不因执行器上下线或会话改名而变——改名不迁移目录，靠这一列把旧目录找回来。 */
    private String wsRoot;
}
