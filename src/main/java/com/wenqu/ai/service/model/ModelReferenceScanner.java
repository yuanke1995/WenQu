package com.wenqu.ai.service.model;

import com.wenqu.ai.vo.provider.ProviderReferenceVo;
import com.wenqu.ai.vo.provider.ProviderReferencesVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.knowledge.KnowledgeBaseReferenceFinder;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.workflow.WorkflowReferenceFinder;

/**
 * 模型引用扫描器：回答「这个供应商/模型到底被谁在用」。
 *
 * <h3>为什么抽出独立服务</h3>
 * 这套检查若内联在 {@code ModelRegistryService.deleteProvider} 里（refs 是方法内局部变量），
 * 就只有「删除时被拒绝」这一个场景能用。额度不足时用户真正需要的恰恰相反——他要知道该去
 * 哪里把引用改掉，「你知道有问题」本身没用，「你有问题的地方在这里」才有用。
 * 停用供应商走的是同一份清单：清单少一类，界面就会理直气壮地说「没有地方在用」，
 * 而用户回到聊天页/定时任务里照样撞上失败——所以<b>宁可多报也不能漏报</b>。
 *
 * <h3>覆盖的引用源</h3>
 * 独立列按 {@code {providerId}/} 前缀 likeRight 匹配，JSON 槽位按 {@code "{providerId}/} 匹配后
 * 再逐槽解析（避免把同前缀的别的值算进来）：
 * <ol>
 *   <li><b>知识库向量模型</b>（{@code c_ai_knowledge_base.embedding_ref}）——影响面最大，
 *       额度不足会导致该库检索直接失败；</li>
 *   <li><b>知识库图谱模型</b>（{@code graph_model_ref}）——图谱增强链路用；</li>
 *   <li><b>知识库检索/解析参数</b>（{@code query_params.rerank.model}、
 *       {@code parse_params.visionRef}、{@code parse_params.ocrRef}）——一槽一条；
 *       重排失效是静默降质，图片描述/OCR 失败是解析报错；</li>
 *   <li><b>文档图片理解模型</b>（{@code c_ai_document.vision_ref}）——重解析该文档时撞上；</li>
 *   <li><b>定时任务模型覆盖</b>（{@code c_ai_scheduled_job.model_ref}）——每次触发都失败；</li>
 *   <li><b>工作流节点模型</b>（{@code c_ai_workflow.dsl/published_dsl} 里的 modelRef）——运行即失败；</li>
 *   <li><b>个人默认模型</b>（{@code c_ai_user.default_model}）——该用户每一次未指定模型的问答都会撞上；</li>
 *   <li><b>历史个人配置</b>（{@code c_ai_user_config.config_value} 里的遗留行）——界面不可编辑，
 *       只报不计入可改；</li>
 *   <li><b>系统配置槽位</b>（{@code c_ai_config}，如 eval.judgeModel）——影响全平台；</li>
 *   <li><b>游客对话模型</b>（{@code c_ai_agent_share.model_ref}）——公开分享链接的调用方。</li>
 * </ol>
 * 另附<b>会话级覆盖</b>的提示：会话表不逐条扫描（数量大且会话短命），但会在结果里显式说明
 * 「当前会话里可能仍有指向它的历史覆盖」——不静默略过，否则用户改完仍会遇到失败而无解。
 *
 * <h3>与删除守门的关系</h3>
 * {@code deleteProvider} 复用本服务，保证「删不掉」和「改不掉」看到的引用集合完全一致——
 * 两处口径各写一遍必然漂移，出现「删时被拦却找不到地方改」的僵局。
 *
 * <h3>软删行不算引用</h3>
 * 带 {@code deleted} 列的表一律过滤：已删的库/文档/任务没有界面能改回去，列进清单只会把用户
 * 指向一扇已经不存在的门，还会让「共 N 处引用」虚高。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelReferenceScanner {

    private final KnowledgeBaseReferenceFinder kbFinder;
    private final ModelReferenceQueries queries;
    private final WorkflowReferenceFinder workflowFinder;

    /** 会话级覆盖的计数与清除（只有请求者本人这一维能界定范围） */
    private final SessionService sessionService;

    /**
     * 一条引用记录。
     *
     * @param kind   引用类型标识（前端按此决定跳转与展示形态）
     * @param label  中文标签（如「知识库向量模型」）
     * @param name   引用方的可读名称（知识库名 / 用户名 / 配置键）
     * @param id     跳转参数（可空）：多数是引用方主键（库 ID / 工作流 ID）；
     *               系统配置槽位没有主键，这里放该键所属<b>设置面板 key</b>，前端据此开对分组；
     *               文档一行放的是它所属<b>知识库 ID</b>（改文档的入口在库的文档页里）
     * @param hint   补充说明（如「该库检索会直接失败」「影响全平台重排」）
     * @param editable 是否可在界面内直接改掉（系统配置槽位可在设置页改，故为 true；
     *                 会话覆盖无管理入口，为 false）
     */
    public record Reference(String kind, String label, String name, String id, String hint, boolean editable) {
    }

    /** 引用类型常量（前端据此渲染图标/跳转） */
    public static final String KIND_KB_EMBEDDING = "kbEmbedding";
    public static final String KIND_KB_GRAPH = "kbGraph";
    public static final String KIND_KB_RERANK = "kbRerank";
    public static final String KIND_KB_PARSE_VISION = "kbParseVision";
    public static final String KIND_KB_PARSE_OCR = "kbParseOcr";
    public static final String KIND_DOC_VISION = "docVision";
    public static final String KIND_SCHEDULED_JOB = "scheduledJob";
    public static final String KIND_WORKFLOW = "workflow";
    public static final String KIND_USER_DEFAULT = "userDefault";
    public static final String KIND_USER_CONFIG = "userConfig";
    public static final String KIND_CONFIG_SLOT = "configSlot";
    public static final String KIND_AGENT_SHARE = "agentShare";
    public static final String KIND_SESSION = "session";

    /** 单类引用返回条数上限（防止一个供应商被几百个库引用时把响应撑爆；超出只给计数） */
    private static final int PER_KIND_MAX = 50;

    /**
     * 扫描某供应商被引用的全部位置（{@code providerId} 为空或供应商不存在时返回空列表）。
     *
     * @param providerId 供应商 ID
     * @return 引用清单（按影响面排序：知识库 → 文档/任务/工作流 → 个人默认 → 全平台配置 → 其它）
     */
    public List<Reference> referencesOf(String providerId) {
        List<Reference> refs = new ArrayList<>();
        if (providerId == null || providerId.isBlank()){ return refs; }
        String prefix = providerId + "/";

        refs.addAll(kbFinder.references(prefix));
        refs.addAll(queries.docReferences(prefix));
        refs.addAll(queries.scheduledJobReferences(prefix));
        refs.addAll(workflowFinder.references(prefix));
        refs.addAll(queries.userDefaultReferences(prefix));
        refs.addAll(queries.configSlotReferences(prefix));
        refs.addAll(queries.agentShareReferences(prefix));
        refs.addAll(queries.userConfigReferences(prefix));
        return refs;
    }

    /**
     * 引用处数（含请求者本人的会话级覆盖）。
     * <p>供应商列表只给<b>已停用</b>的行算它：停用后「还有几处没改干净」是常驻提醒，
     * 而启用中的行每次开页都扫一遍全部引用表纯属浪费。
     */
    public int countOf(String providerId, String uid) {
        if (providerId == null || providerId.isBlank()){ return 0; }
        int n = referencesOf(providerId).size();
        if (uid != null && !uid.isBlank()) {
            n += Math.max(sessionService.countModelOverridesOf(uid, providerId), 0);
        }
        return n;
    }

    /**
     * 会话级覆盖的提示项（不逐条扫描会话表——量大会拖慢每次额度登记）。
     * 显式列出而不是静默略过：会话级覆盖在聊天页切换模型时写入，历史会话里可能仍有指向它的记录，
     * 用户改完配置仍可能偶发失败，得让他知道还有这条路。
     */
    public Reference sessionHint() {
        return new Reference(KIND_SESSION, "历史会话", "会话级模型覆盖", null,
                "历史会话可能仍保留对它的覆盖（会话级切换模型时写入），必要时在会话内切一次模型即可覆盖", false);
    }

    // ==================== 面向界面的汇总 ====================

    /**
     * 界面用的引用概览：按类型分组 + 总数 + 可改数量，<b>并附上会话级覆盖的提示项</b>。
     *
     * @param providerId 供应商 ID
     * @return {total, editableCount, items:[Reference], byKind:{kind:count}, hasBlocking}
     */
    public ProviderReferencesVo overviewOf(String providerId) {
        return overviewOf(providerId, null);
    }

    /**
     * @param uid 请求者 uid。给了才逐条扫本人会话里的覆盖并给出<b>条数与一键清除</b>；
     *            不给（额度通知这类非请求线程）保持原来的泛化提示项——扫会话表既超出该场景的边界，
     *            也没有「谁的会话」这个概念可依。
     */
    public ProviderReferencesVo overviewOf(String providerId, String uid) {
        List<Reference> refs = new ArrayList<>(referencesOf(providerId));
        // 会话级覆盖必须显式列出来，不能静默略过：漏掉它会让用户改完所有可见引用仍偶发失败、且无从排查
        int sessionCount = uid == null || uid.isBlank() || providerId == null || providerId.isBlank()
                ? -1 : sessionService.countModelOverridesOf(uid, providerId);
        if (sessionCount > 0) {
            refs.add(new Reference(KIND_SESSION, "历史会话", sessionCount + " 条会话上次用的模型在这个供应商下",
                    null, "这些会话此后每轮都会撞上「模型已停用」，可一次清除这些会话的选择", true));
        } else if (sessionCount < 0) {
            refs.add(sessionHint());
        }
        Map<String, Integer> byKind = new LinkedHashMap<>();
        int editable = 0;
        for (Reference r : refs) {
            byKind.merge(r.kind(), 1, Integer::sum);
            if (r.editable()){ editable++; }
        }
        return new ProviderReferencesVo(
                refs.size(),
                editable,
                refs.stream().map(r -> new ProviderReferenceVo(
                        r.kind(), r.label(), r.name(), r.id(), r.hint(), r.editable())).toList(),
                byKind,
                // 存在不可就地修改的引用（如会话覆盖）时提示用户还需额外处理，避免改完仍失败
                refs.stream().anyMatch(r -> !r.editable()),
                // 前端「清除这些会话的选择」按钮要的就是这个数：零就整个按钮不出现
                Math.max(sessionCount, 0));
    }

    // ==================== 工具 ====================

    /**
     * 引用清单的一行文本（通知文案用——通知里必须能看出「谁在用」，
     * 只说「某供应商额度不足」用户依然不知道该改哪里）。
     */
    public static String summarize(List<Reference> refs, int maxItems) {
        if (refs == null || refs.isEmpty()){ return ""; }
        Map<String, List<Reference>> grouped = groupByLabel(refs);
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (Map.Entry<String, List<Reference>> e : grouped.entrySet()) {
            if (shown >= maxItems) {
                appendSeparated(sb, e.getKey() + " 还有 " + e.getValue().size() + " 处未列出");
                break;
            }
            int before = shown;
            for (Reference r : e.getValue()) {
                if (shown >= maxItems){ break; }
                appendName(sb, e.getKey(), r.name(), shown == before);
                shown++;
            }
            if (e.getValue().size() > shown) {
                appendSeparated(sb, e.getKey() + " 共 " + e.getValue().size() + " 处");
            }
        }
        return sb.toString();
    }

    private static Map<String, List<Reference>> groupByLabel(List<Reference> refs) {
        Map<String, List<Reference>> grouped = new LinkedHashMap<>();
        for (Reference r : refs) {
            grouped.computeIfAbsent(r.label(), k -> new ArrayList<>()).add(r);
        }
        return grouped;
    }

    private static void appendSeparated(StringBuilder sb, String text) {
        if (sb.length() > 0){ sb.append("；"); }
        sb.append(text);
    }

    private static void appendName(StringBuilder sb, String label, String name, boolean firstOfGroup) {
        if (firstOfGroup) {
            appendSeparated(sb, label + "：" + name);
        } else {
            sb.append('、').append(name);
        }
    }
}
