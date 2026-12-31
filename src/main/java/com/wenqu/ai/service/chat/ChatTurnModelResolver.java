package com.wenqu.ai.service.chat;

import java.util.function.Function;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.model.User;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.session.SessionService;

/**
 * 问答轮模型解析协作者：请求覆盖 > 会话固定 > 个人默认；失效模型按归属提示与降级处置。
 *
 * <p>从 {@link ChatService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
public class ChatTurnModelResolver {

    private final ModelRegistryService modelRegistryService;
    private final SessionService sessionService;
    private final ChatIdentityLoader identityLoader;

    public ChatTurnModelResolver(ModelRegistryService modelRegistryService, SessionService sessionService,
                                 ChatIdentityLoader identityLoader) {
        this.modelRegistryService = modelRegistryService;
        this.sessionService = sessionService;
        this.identityLoader = identityLoader;
    }

    /** 解析本轮生效模型与需对用户交代的文案。 */
    public ChatService.TurnModel resolve(ChatCommand cmd) {
        String uid = cmd.getUserId();
        User prefUser = identityLoader.loadPrefUser(uid);
        // 归属这条判据只在「问的就是请求者自己能不能用这个供应商」时才成立：游客对话用的是分享主登记的
        // 模型、SYSTEM 身份的会话没有可判归属的用户，按他们的身份判必然判成「不属于你」，于是把好用的模型判死
        boolean judgeOwnership = !cmd.isGuestMode() && uid != null && !uid.isBlank()
                && !RequestUser.SYSTEM.equals(uid);
        String role = identityLoader.roleOf(prefUser);
        Function<String, ModelRegistryService.Usability> probe =
                ref -> modelRegistryService.referenceUsability(ref, uid, role, judgeOwnership);
        Function<String, String> why =
                ref -> modelRegistryService.issueMessage(probe.apply(ref));

        String override = cmd.getModelOverride() == null ? "" : cmd.getModelOverride().trim();
        String personal = prefUser == null || prefUser.getDefaultModel() == null
                ? "" : prefUser.getDefaultModel().trim();
        if (!override.isEmpty()) {
            return resolveOverride(override, probe, why);
        }
        var pin = sessionService.sessionPinOf(cmd.getSessionId());
        // 访客不认「会话钉选」：访客会话那一列是每轮 recordTurnModel 顺手写进去的机器副作用，访客从头到尾
        // 没做过任何模型决定。认了它，发布者把对话模型切回「跟随发布者个人默认模型」之后，老访客会话会一直
        // 钉在被换掉的那个模型上——而这一档要跟随的偏偏是发布者的默认，不是「这个访客第一次用了谁」。
        // （顺带：下面那行清钉选的 updateModel 按发布者 uid 校验归属，访客会话不属他 ⇒ 钉住的模型一失效就 403）
        if (!cmd.isGuestMode() && !pin.model().isEmpty()) {
            return resolvePinned(new PinnedInput(cmd, uid, pin, personal, probe, why));
        }
        return resolvePersonal(personal, probe, why);
    }

    /** 请求显式覆盖的模型：失效时不自动改选，直接 fail-loud 说出原因。 */
    private ChatService.TurnModel resolveOverride(String override,
                                                  Function<String, ModelRegistryService.Usability> probe,
                                                  Function<String, String> why) {
        var u = probe.apply(override);
        return u.usable() ? new ChatService.TurnModel(override, null, null)
                : new ChatService.TurnModel("", null, "你选的模型" + why.apply(override)
                        + "，这一轮没有作答。请在下方重新选一个模型。");
    }

    private record PinnedInput(ChatCommand cmd, String uid, SessionService.SessionPin pin, String personal,
                               Function<String, ModelRegistryService.Usability> probe,
                               Function<String, String> why) {
    }

    /** 会话固定模型：失效则清掉钉选并回落个人默认（或报未指定模型）。 */
    private ChatService.TurnModel resolvePinned(PinnedInput in) {
        ChatCommand cmd = in.cmd();
        String uid = in.uid();
        SessionService.SessionPin pin = in.pin();
        String personal = in.personal();
        Function<String, ModelRegistryService.Usability> probe = in.probe();
        Function<String, String> why = in.why();
        var u = probe.apply(pin.model());
        if (u.usable()){ return new ChatService.TurnModel(pin.model(), null, null); }
        sessionService.updateModel(uid, cmd.getSessionId(), "");
        // 还没有消息的行上，这个失效值是「新建对话」复用空会话留下的历史脏值：这一轮用户什么都没
        // 选过，静默清掉就好。弹一条「已清除你上次选的东西」会让人以为自己对这条新对话做过决定
        String gone = pin.empty() ? ""
                : "这个会话上次用的模型" + why.apply(pin.model()) + "，已清除这个会话的选择";
        if (personal.isEmpty()) {
            return new ChatService.TurnModel("", null, gone.isEmpty()
                    ? "未指定模型：请在对话右上角选择模型，或在个人设置中配置默认模型"
                    : gone + "。请选一个模型作答，或在个人设置里设一个默认模型。");
        }
        var pu = probe.apply(personal);
        if (!pu.usable()) {
            String defaultDead = "你的默认模型" + why.apply(personal)
                    + "。请在个人设置里改一次，或直接在这一轮选一个模型。";
            return new ChatService.TurnModel("", null, gone.isEmpty() ? defaultDead : gone + "；而" + defaultDead);
        }
        return new ChatService.TurnModel(personal, gone.isEmpty() ? null
                : gone + "，本轮改用你的默认模型「" + pu.label() + "」回答。", null);
    }

    /** 个人默认模型（无钉选时）：空则保持未指定，失效则 fail-loud。 */
    private ChatService.TurnModel resolvePersonal(String personal,
                                                  Function<String, ModelRegistryService.Usability> probe,
                                                  Function<String, String> why) {
        if (personal.isEmpty()){ return new ChatService.TurnModel("", null, null); }
        var pu = probe.apply(personal);
        return pu.usable() ? new ChatService.TurnModel(personal, null, null)
                : new ChatService.TurnModel("", null, "你的默认模型" + why.apply(personal)
                        + "，这一轮没有作答。请在个人设置里改一次，或直接在这一轮选一个模型。");
    }
}
