package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * AI 消息表实体
 *
 * @author yuanke
 */
@Data
@TableName("c_ai_message")
public class Message {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    /** 所属会话ID */
    private String sessionId;

    /** 角色: user / assistant */
    private String role;

    /** 消息内容 */
    private String content;

    /** 思考过程全文（深度思考） */
    private String thinking;

    /** 关联图片URL (JSON数组字符串) */
    private String images;

    /** 引用来源 (JSON数组字符串: [{ref,knowledgeId,docId,fileName,title,snippet}]) */
    private String sources;
    /** 检索状态行数据 (JSON: keywords/refs/terms) */
    private String retrieved;
    /** 相关推荐问句 (JSON数组字符串)：随助手消息落库，刷新后仍可回看"接下来可以" */
    private String related;
    /**
     * 本轮降级事件 (JSON数组字符串: [{level,code,msg}])。
     * 与 related 同口径：需随消息落库，否则刷新/切会话后「本轮未能…」那条提示就没了——
     * 用户看见过却回头查不到，等于这一轮没降过级。空列表不落库（多数轮次没有降级）。
     */
    private String degradations;
    /**
     * 本轮警示条（最后一条 warn 帧的原文，如「沙盒基建异常：沙盒写入未执行…」）。
     * <p>它需随消息落库：否则用户当场看见这一轮被沙盒或权限档挡下过，刷新一次就当没发生过。
     * 与 degradations 分开存——那一列是 {@code chat.retrievalDebugEnabled} 管的内部排障信息，
     * 这一列是给用户看的。
     */
    private String warnMsg;
    /** 产物交付 (JSON数组: [{url,filename,size,description}]，原始 URL 存库、展示层签名) */
    private String artifacts;

    /**
     * 工具调用过程 (JSON数组: [{name,status,startedAtMs,elapsedMs,waitedMs,args,result|error}])。
     * startedAtMs 是服务端墙上开始时刻（跨度要落在同一个钟上才减得出来），elapsedMs 是这一次实际跑掉的
     * 时长，waitedMs 是其中被「等你读卡答题」盖住的那段（算整段跨度时要减）。字段缺位＝这一条没计时，
     * 不等于跑了 0 毫秒——前端据此不显示数字。
     */
    private String toolCalls;

    /**
     * 回答时间线 (JSON数组: [{kind:'text',from,to} | {kind:'tool',i} | {kind:'artifact',i}])。
     * 记录正文与工具卡片/产物卡片的交错顺序：文本段只存 content 的字符区间，工具段存 toolCalls 下标，
     * 产物段存 artifacts 下标。刷新/历史会话据此还原「边想边做」的交错视图（不落库则只能整段正文+底部汇总）。
     */
    private String timeline;

    /**
     * 过程独白全文 (<process> 标签内的模型思考叙述，与正文分流)。
     * 时间线 process 段 {kind:'process',from,to} 的区间指向本字段，前端灰字弱化渲染、不与正文混淆。
     */
    private String processText;

    /**
     * 显示块投影 (JSON: {v,turnId,blocks:[{id,kind,...}]})：正文/思考/过程/工具/插话/产物各成一块，
     * 文本块自带全文，工具块自带完整条目，不再用字符区间与并行数组下标。
     * NULL=旧消息，前端按 {@link #timeline} 与 {@link #processText} 兜底。
     */
    private String blocks;

    /** Token 用量 (JSON: context/budget/hits/output/prompt/outputIsReal/total)，随助手消息落库供历史回看 */
    private String tokens;

    /**
     * 每轮文件改动 (JSON: {turnId, files:[{path,added,deleted,binary?,oversized?}], total, added, deleted})。
     * 只存相对路径与行数，不含任何文件内容——内容留在执行器本机的快照/捕获里，点开差异时现算。
     * NULL=该轮没记录（非本机工作区/执行器离线/快照失败/没有改动）。
     */
    private String changes;

    /** 本轮生效模型引用（助手消息落库；用量统计按模型分组的依据，存量行为 NULL 归入未知） */
    private String model;

    /** 附件元信息 (JSON数组: [{name,mime,size}]，不含内容本体，气泡回显) */
    private String attachments;

    /**
     * 本轮生效的智能体（助手消息才有值；取自会话级绑定的当轮快照）。
     * 落库意义：回答归属可追溯（"这条是谁答的"），且智能体改名/删除后历史仍如实回显。
     */
    private String agentId;

    /** 本轮智能体名称快照（与 agentId 同时落库，供气泡/历史直接展示） */
    private String agentName;

    /** 消息序号 (会话内递增) */
    private Integer sequence;

    /**
     * 分支版本组键（编辑重发/重新生成）：同一位置的各版本代表消息共用一个组。
     * 代表消息 = 编辑分支的新用户消息 / 重新生成分支的新旧回答；组内按 sequence 排序即版本序列，
     * 其中 deleted=0 的是当前激活版本。NULL=不属于任何版本组。
     */
    private String variantGroup;

    /**
     * 该版本被替换时刻的可见尾部消息 ID 快照（JSON 数组，含本条）。
     * 切回该版本时按快照精确恢复整条分支（嵌套子分支也一并还原）；
     * sessionRetentionDays 物理清理后快照失效，切换接口返回「已过保留期」。
     */
    private String variantTail;

    /**
     * @ 引用（用户显式 @ 的知识库/文档/智能体）：用户消息常驻标注，刷新/历史回显均保留。
     * 需随用户消息落库，保证刷新后 @ 引用仍在、重新生成不丢引用。
     * JSON 数组字符串：[{type:'kb'|'doc'|'agent', id, name, kbId}]（type=doc 时 kbId 由服务端回填）。
     */
    private String mentions;

    /**
     * # 历史引用（用户从本会话历史显式挑选的问答）：用户消息常驻标注，刷新/历史回显均保留。
     * JSON 数组字符串：[{messageId, role, content}]（role/content 由服务端按库回填，不采信客户端传值）。
     */
    private String historyRefs;

    /**
     * $ 点名技能（用户从输入框点名的本轮技能名）：用户消息常驻标注，刷新/历史回显均保留。
     * JSON 数组字符串：["技能名"]。随用户消息落库，保证刷新后技能标注仍在、重新生成/编辑重发不丢技能。
     */
    private String skills;

    /**
     * 计划批准卡 (JSON: {plan,status})：计划模式（人在回路）本轮的执行计划与裁决结果随助手消息落库，
     * 刷新/历史回显按轮重建气泡里的计划卡（否则刷新即丢、只留得住最新一张待确认）。
     * status=approved（plan 为可能被用户编辑过的批准稿）/ rejected（plan 为模型原稿）；NULL=本轮未走计划模式。
     */
    private String plan;

    /**
     * 目标指令回声（值＝目标 id）：这条用户提问是把一件事设为目标。
     * <p>为什么要在对话里留这一条：目标横跨多轮，状态与证据都在会话级那一份上（摘要条＋详情面板），
     * 换过目标之后旧的那条只剩 {@code c_ai_goal} 一行——对话里读不出「什么时候定的什么目标」。
     * 前端据此在气泡上挂命令标注，并按「指令不是提问」撤掉普通消息动作（重发/重新生成都没有意义）。
     * <p>NULL＝普通提问（存量目标不落这一条，不回填）。
     */
    private String goalCommand;

    /**
     * 本轮身份（一问一答共用一个 turnId，与 {@code c_ai_session_event.turn_id} 同源）。
     * <p>为什么落库：会话事件账本按 turnId 记录「这一轮怎么跑出来的」，消息侧若不落这个键——
     * 过程回放只能整会话列出来看，点不到「这一条回答的过程」。有了它，逐气泡一个「过程」入口即可精确取本行那一轮。
     * <p>版本组（编辑重发/重新生成）各行带**各自那一轮**的 id：每个版本都是一次独立执行，
     * 回放各自的过程才是如实回显；切成哪个版本就看不到另一个版本的旧账本。
     * <p>存量行为 NULL（存量行无此关联键）：前端按「本轮无过程记录」处理，不假装它是空轮。
     */
    private String turnId;

    /**
     * 本轮终止原因（记在**用户提问**上）：{@code stopped}=用户叫停且本轮没产出任何回答。
     * <p>为什么记在问上而不是落一条「已停止」的空回答：仓库既有口径是空的回答留在对话里比不留更碍眼
     * （分享页同款处理）；而「这一问没有回答」本就是那一问的事实。半程回答/只有工具卡的轮次不走这里
     * ——那些已经有 assistant 消息带着「⏹ 已停止本轮」标记可看。
     */
    private String endReason;

    /**
     * 本轮失败原因（发给用户的那一句 error 帧原文）：模型不可用、额度不足、并发被拒、引擎异常兜底……
     * <p>挂在<b>本轮最后一行</b>上：跑出了半截回答就挂在回答上（与实时那颗错误卡同位），
     * 什么都没产出就挂在那一问上（与 {@link #endReason} 同位——「这一问没答上来」本就是那一问的事实）。
     * <p>为什么必须落库：这一句若不落库，用户当场看见「这个模型已经不能用了」，
     * 刷新一次就等于没发生过，读到的是一轮凭空断掉的对话。
     * <p>NULL＝本轮没失败。
     */
    private String failMsg;

    private LocalDateTime createTime;

    @TableLogic
    private Integer deleted;
}
