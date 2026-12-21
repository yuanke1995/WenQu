package com.wenqu.ai.service.model;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AgentShareMapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.ConfigMapper;
import com.wenqu.ai.mapper.ScheduledJobMapper;
import com.wenqu.ai.mapper.UserConfigMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Config;
import com.wenqu.ai.model.ScheduledJob;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.UserConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 模型引用的各类数据源扫描（每个引用源一段查询 + 槽位解析）。
 */
@Component
@RequiredArgsConstructor
class ModelReferenceQueries {

    private final UserMapper userMapper;
    private final UserConfigMapper userConfigMapper;
    private final ConfigMapper configMapper;
    private final AgentShareMapper agentShareMapper;
    private final AiDocumentMapper documentMapper;
    private final ScheduledJobMapper scheduledJobMapper;
    private final ConfigService configService;
    private final ConfigSchemaService configSchema;

    /** 单类引用返回条数上限（防止一个供应商被几百个库引用时把响应撑爆；超出只给计数） */
    private static final int PER_KIND_MAX = 50;

    /** 文档级图片理解模型覆盖（上传时单独指定过的那批；重解析该文档时撞上） */
    List<ModelReferenceScanner.Reference> docReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        for (AiDocument d : documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getDeleted, 0)
                .likeRight(AiDocument::getVisionRef, prefix))) {
            if (out.size() >= PER_KIND_MAX) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_DOC_VISION,
                        "文档图片理解模型", "更多文档", null, "以上未列全，按知识库逐库检查", false));
                break;
            }
            out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_DOC_VISION,
                    "文档图片理解模型", d.getFileName(), d.getKbId(),
                    "重解析该文档时图片理解会失败", true));
        }
        return out;
    }

    /** 定时任务模型覆盖：每次触发都失败，且失败发生在没人看着的夜里 */
    List<ModelReferenceScanner.Reference> scheduledJobReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        for (ScheduledJob j : scheduledJobMapper.selectList(new LambdaQueryWrapper<ScheduledJob>()
                .eq(ScheduledJob::getDeleted, 0)
                .likeRight(ScheduledJob::getModelRef, prefix))) {
            if (out.size() < PER_KIND_MAX) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_SCHEDULED_JOB,
                        "定时任务", j.getName(), j.getId(),
                        "该任务每轮都会失败（结果会话里只留一条报错）", true));
            }
        }
        return out;
    }

    /** 个人默认模型：该用户未显式选模型的每一轮问答都会用到 */
    List<ModelReferenceScanner.Reference> userDefaultReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        List<User> users = userMapper.selectList(new LambdaQueryWrapper<User>()
                .likeRight(User::getDefaultModel, prefix));
        for (User u : users) {
            if (out.size() < PER_KIND_MAX) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_USER_DEFAULT,
                        "个人默认模型", displayName(u), u.getUid(),
                        "该用户未选模型时的默认模型", true));
            }
        }
        return out;
    }

    /**
     * 系统配置槽位：影响面最大（全平台）。
     * 沿用 {@code deleteProvider} 的过滤口径——只有活跃键且非个人专属键才算「可改的引用」；
     * 退役键/个人专属键的遗留行只提示不计入（界面无处可改，列为引用只会让用户找不到地方下手）。
     */
    List<ModelReferenceScanner.Reference> configSlotReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        List<Config> rows = configMapper.selectList(new LambdaQueryWrapper<Config>()
                .likeRight(Config::getConfigValue, prefix));
        for (Config c : rows) {
            if (out.size() < PER_KIND_MAX) {
                boolean editable = configService.isLiveKey(c.getConfigKey())
                        && !configService.isPersonalOnly(c.getConfigKey());
                // id 位放设置面板 key：前端据此把设置页开到对的那一组
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_CONFIG_SLOT,
                        "系统配置", c.getConfigKey(),
                        editable ? configSchema.panelOf(c.getConfigKey()) : null,
                        "影响全平台", editable));
            }
        }
        return out;
    }

    /** 游客对话模型：公开分享链接的对话方 */
    List<ModelReferenceScanner.Reference> agentShareReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        List<AgentShare> shares = agentShareMapper.selectList(new LambdaQueryWrapper<AgentShare>()
                .likeRight(AgentShare::getModelRef, prefix));
        for (AgentShare s : shares) {
            if (out.size() < PER_KIND_MAX) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_AGENT_SHARE,
                        "游客对话模型", "分享链接 " + shortToken(s.getToken()),
                        s.getAgentId(), "公开链接的访客对话会失败", true));
            }
        }
        return out;
    }

    /**
     * 个人设置里的模型引用。
     * <p>当前 schema 已不再标记任何 personal 字段，
     * 所以命中的只会是历史存量行——<b>界面上没有地方能改它</b>，故 {@code editable=false}：
     * 给一个跳不过去的「去修改」比不给按钮更糟。
     */
    List<ModelReferenceScanner.Reference> userConfigReferences(String prefix) {
        List<ModelReferenceScanner.Reference> out = new ArrayList<>();
        List<UserConfig> rows = userConfigMapper.selectList(new LambdaQueryWrapper<UserConfig>()
                .likeRight(UserConfig::getConfigValue, prefix));
        for (UserConfig c : rows) {
            if (out.size() < PER_KIND_MAX) {
                out.add(new ModelReferenceScanner.Reference(ModelReferenceScanner.KIND_USER_CONFIG,
                        "历史个人配置", c.getConfigKey(), c.getUid(),
                        "个人设置入口已下线，这一行是历史存量；它不影响当前问答，可忽略", false));
            }
        }
        return out;
    }

    /** 用户显示名（username 为空时退回 uid 前 8 位，至少能认出是谁） */
    private static String displayName(User u) {
        if (u.getUsername() != null && !u.getUsername().isBlank()){ return u.getUsername(); }
        String uid = u.getUid();
        if (uid == null){ return "(未知用户)"; }
        return uid.length() > 8 ? uid.substring(0, 8) : uid;
    }

    /** 分享令牌只展示头尾（避免把完整可用令牌抄进通知文案） */
    private static String shortToken(String token) {
        if (token == null || token.isBlank()){ return "(无)"; }
        return token.length() <= 10 ? token : token.substring(0, 4) + "…" + token.substring(token.length() - 4);
    }
}
