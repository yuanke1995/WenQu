package com.wenqu.ai.dto;

import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.NotBlank;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 聊天请求 DTO
 *
 * @author yuanke
 */
@Data
@Schema(description = "聊天请求")
public class ChatRequest {
    @Schema(description = "会话 ID（为空则自动创建新会话）", example = "uuid-xxxx")
    private String sessionId;

    @NotBlank(message = "请输入问题")
    @Schema(description = "用户问题", example = "如何创建评分组件？", requiredMode = Schema.RequiredMode.REQUIRED)
    private String question;

    @Schema(description = "用户上传图片（data URL 格式，如 data:image/jpeg;base64,xxx）")
    private List<String> images;

    @Schema(description = "用户上传附件（文档类，非图片）：先经 /chat/attachment 上传换 fileId，这里只带引用（不内联内容）")
    private List<Attachment> attachments;

    @Schema(description = "输入框 @ 引用：kb=检索收窄到这些知识库；doc=该文档的块强制进上下文；agent=临时委派该智能体作答本轮（会话绑定不变）")
    private List<Mention> mentions;

    @Schema(description = "输入框 # 引用的会话历史消息：服务端按 messageId 从当前会话读回内容，前置进本轮上下文（不信任客户端传的任何文本）")
    private List<HistoryRef> historyRefs;

    /**
     * # 历史引用（用户从本会话历史中显式挑选的问答）：
     * messageId 必须属于当前会话（服务端同步段校验，fail-loud：不存在/跨会话直接拒绝）。
     * 与 @ doc 的差异：doc 从知识库取解析块，这里从会话消息表取原文——
     * 内容一律服务端按 id 查库回填，客户端只传引用不传文本。
     */
    @Data
    @Schema(description = "# 历史引用项")
    public static class HistoryRef {
        @Schema(description = "被引用的消息 ID（须属于当前会话）", example = "uuid-xxxx")
        private String messageId;

        @Schema(description = "角色（服务端按库回填：user / assistant），客户端传值不采信", example = "assistant")
        private String role;

        @Schema(description = "消息内容（服务端按库回填，客户端传值不采信）")
        private String content;
    }

    /**
     * @ 引用（用户显式指定，优先于智能体配置）：
     * <ul>
     *   <li>{@code kb}：本轮检索范围收窄到被引库；</li>
     *   <li>{@code doc}：该文档的内容块**不经检索直接前置**进上下文（用户认为它相关，不该被相关性门/排序挡掉）；</li>
     *   <li>{@code agent}：本轮点名先咨询该助手（子智能体也可被点名）——视为当场授权，不受该智能体的
     *       委派清单限制；一轮只取首位助手点名（多传直接拒绝），执行期仍按完整问答子轮运行。</li>
     * </ul>
     * 服务端会按当前用户做可见性校验（fail-loud：不可见/不存在直接拒绝，不静默忽略）。
     */
    @Data
    @Schema(description = "@ 引用项")
    public static class Mention {
        @Schema(description = "类型：kb=知识库 / doc=文档 / agent=智能体（本轮点名咨询）", example = "doc")
        private String type;

        @Schema(description = "资源 ID", example = "uuid-xxxx")
        private String id;

        @Schema(description = "展示名（仅回显参考，服务端不信任该值，以 id 查库为准）", example = "需求说明.docx")
        private String name;

        @Schema(description = "type=doc 时由服务端回填的所属知识库 ID（检索范围据此收窄到该库）")
        private String kbId;
    }

    @Schema(description = "本轮指定使用的技能名列表（输入框「+」菜单主动选用；注入技能全文到本轮 system prompt）")
    private List<String> skills;

    /**
     * 聊天附件（文档类）：图片走 images（多模态 data URL），其余文件先上传换 fileId，
     * 服务端按 (fileId, 当前用户) 读回并解析文本注入本轮上下文。
     * <p>不再内联 base64：5×15MB 附件会打出 ~100MB 的 JSON body，弱网必挂且失败要整包重传。
     */
    @Data
    @Schema(description = "聊天附件")
    public static class Attachment {
        @Schema(description = "上传接口返回的文件标识（/chat/attachment）", example = "3f2b...c9")
        private String fileId;

        @Schema(description = "文件名（含扩展名；仅回显与类型判定用，服务端以元信息为准）", example = "需求说明.docx")
        private String name;

        @Schema(description = "MIME 类型",
                example = "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        private String mime;
    }

    @Schema(description = "是否深度思考（思考流式展示 + 多路检索增强）", example = "false")
    private boolean deepThink;

    @Schema(description = "计划模式（人在回路）：true=模型先只产出一份执行计划（计划轮不执行任何工具，"
            + "流式 deep_plan_delta 下发），经 deep_plan_approval 事件交用户批准/编辑后再按计划进入正式回答轮；"
            + "拒绝或超时=本轮终止。本轮没有启用的工具时自动降级为普通回答（登记降级提示）")
    private boolean planMode;

    @Schema(description = "重新计划所基于的旧计划批准 ID（可选）：仅计划模式有效。"
            + "服务端按它取上一版已批准计划与该轮执行清单，拼进本轮计划提示词，"
            + "并把血缘落进新计划记录（刷新/换设备后仍能恢复「调整自 vN」）。"
            + "不存在/不属于本会话/未批准时忽略，不影响本轮正常出计划")
    private String planBaseId;

    @Schema(description = "本轮思考档位：low/medium/high/xhigh/max；须为生效模型在模型库登记的「支持档位」之一"
            + "（前端只在模型支持的档位里给出可选项）。空=用模型登记的默认档位。"
            + "auto=默认（不发送）：思考字段整段不下发，交网关默认；与关闭思考（deepThink=false 且档位为空，"
            + "按方言发 disabled）区分。非法值一律忽略并回退默认档位，不静默改写用户选择。")
    private String reasoningLevel;

    @Schema(description = "智能体 ID；空=默认智能体（isDefault），未设默认则走全局配置（P5：会话不再锁定，每轮按本参数解析）；"
            + "其他非空值=该轮问答按该智能体的提示词/工具/知识库范围执行；空=继承全局配置")
    private String agentId;

    @Schema(description = "会话级模型覆盖（引用 providerId/modelId 或遗留模型名；仅用户在聊天页手动切换时传，"
            + "显式携带会落库到会话、后续轮次刷新/换端仍生效；空=沿用会话已存覆盖，无则个人默认，全局兜底已退役）")
    private String model;

    @Schema(description = "重新生成/自动重试标记：true=该问题的用户消息已随上一轮请求即时落库，后端跳过重复落库（防重发产生重复历史行）")
    private boolean regenerate;

    @Schema(description = "重新生成时被替换的旧回答消息 ID：落库前软删该条，历史里只留最新一版"
            + "（不传则新回答会与旧回答并存，刷新后同一问题出现两条答案）")
    private String replaceMessageId;

    @Schema(description = "编辑重发：被编辑的用户消息 ID（须属于当前会话）。服务端把该消息及其后的旧分支"
            + "整体软删留档（可切换回看），编辑后的内容作为新分支重新生成")
    private String editMessageId;

    @Schema(description = "插话续发标记：true=这句话是用户在上一轮回答跑到一半时补的方向，"
            + "不是一次新提问。服务端据此在问题前加一句上下文声明。不带这个标记，"
            + "模型会把插话当成用户又问了一遍（短问答场景必现），插话的语义就废了")
    private boolean fromSteer;

    @Schema(description = "调用变量（嵌入方随轮传入的业务上下文，如 userId/orderId/pageUrl）："
            + "注入本轮用户消息的「调用方上下文」段（数据身份，经信封消毒）。"
            + "≤32 项、键 [A-Za-z0-9_]≤64 字符、单值 ≤4096 字符、总量 ≤32KB；不进系统提示词（系统提示词按会话常驻缓存）")
    private Map<String, String> variables;

    @Schema(description = "本轮请求开启团队模式（可选；网页自然语言由服务端规则识别，显式客户端可直接传 true）")
    private Boolean teamMode;
}
