package com.wenqu.ai.agent.slash;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.run.RunLiveEventPublisher;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.teamapi.TeamWebService;
import com.wenqu.ai.vo.slash.SlashCommandVo;

/** /team 命令与服务层校验：目录过滤、参数解析、归属/活轮拦截、与面板同一写路径。 */
class SlashCommandServiceTest {

    private static final String UID = "u1";
    private static final String SID = "s1";

    private SessionService sessionService;
    private RunLiveEventPublisher chatRunBus;
    private TeamWebService teamWebService;
    private SlashCommandService service;

    @BeforeEach
    void setUp() {
        sessionService = mock(SessionService.class);
        chatRunBus = mock(RunLiveEventPublisher.class);
        teamWebService = mock(TeamWebService.class);
        SlashCommandRegistry registry = new SlashCommandRegistry(
                List.of(new TeamSlashCommand(teamWebService, sessionService)));
        service = new SlashCommandService(registry, sessionService, chatRunBus);
        when(sessionService.sessionById(SID)).thenReturn(session("chat"));
    }

    private static Session session(String kind) {
        Session s = new Session();
        s.setId(SID);
        s.setKind(kind);
        return s;
    }

    private SlashCommandResult run(String sid, String line) {
        return service.execute(new SlashCommandContext(UID, sid), line);
    }

    @Test
    @DisplayName("目录：有会话下发 /team，无会话不下发 requiresSession 命令")
    void catalogFiltersBySession() {
        List<SlashCommandVo> withSession = service.catalog(new SlashCommandContext(UID, SID));
        assertEquals(1, withSession.size());
        SlashCommandVo vo = withSession.get(0);
        assertEquals("team", vo.name());
        assertEquals(List.of("团队"), vo.aliases());
        assertEquals("server", vo.executor());
        assertTrue(vo.requiresSession());
        assertTrue(vo.mutates());

        assertTrue(service.catalog(new SlashCommandContext(UID, null)).isEmpty());
        assertTrue(service.catalog(new SlashCommandContext(UID, "  ")).isEmpty());
    }

    @Test
    @DisplayName("/team：走 TeamWebService.setEnabled(uid,sid,true) 并返回 team 刷新效果")
    void teamOnTogglesViaSameService() {
        SlashCommandResult r = run(SID, "/team");
        assertEquals(SlashCommandResult.Kind.SUCCESS, r.kind());
        assertEquals("已开启智能体团队", r.text());
        assertEquals(Boolean.TRUE, r.effects().get("team"));
        verify(teamWebService).setEnabled(UID, SID, true);

        SlashCommandResult r2 = run(SID, "/团队");
        assertEquals(SlashCommandResult.Kind.SUCCESS, r2.kind());
        verify(teamWebService, org.mockito.Mockito.times(2)).setEnabled(UID, SID, true);
    }

    @Test
    @DisplayName("/team 无参即开启；不保留 on/off 参数（带参报用法）")
    void teamWithoutArgsEnables() {
        SlashCommandResult r = run(SID, "/team");
        assertEquals(SlashCommandResult.Kind.SUCCESS, r.kind());
        assertEquals("已开启智能体团队", r.text());
        assertEquals(Boolean.TRUE, r.effects().get("team"));
        verify(teamWebService).setEnabled(UID, SID, true);

        SlashCommandResult alias = run(SID, "/团队");
        assertEquals(SlashCommandResult.Kind.SUCCESS, alias.kind());
        verify(teamWebService, org.mockito.Mockito.times(2)).setEnabled(UID, SID, true);

        SlashCommandResult off = run(SID, "/team off");
        assertEquals(SlashCommandResult.Kind.ERROR, off.kind());
        assertTrue(off.text().contains("用法"));
        verify(teamWebService, never()).setEnabled(UID, SID, false);
    }

    @Test
    @DisplayName("/team 坏参数：返回用法，不触发写入")
    void teamBadArgs() {
        SlashCommandResult r = run(SID, "/team maybe");
        assertEquals(SlashCommandResult.Kind.ERROR, r.kind());
        assertTrue(r.text().contains("用法"));
        verify(teamWebService, never()).setEnabled(anyString(), anyString(), anyBoolean());
    }

    @Test
    @DisplayName("成员会话拒绝切换团队模式")
    void memberSessionRejected() {
        when(sessionService.sessionById(SID)).thenReturn(session(SessionService.KIND_TEAM));
        SlashCommandResult r = run(SID, "/team");
        assertEquals(SlashCommandResult.Kind.ERROR, r.kind());
        assertTrue(r.text().contains("成员"));
        verify(teamWebService, never()).setEnabled(anyString(), anyString(), anyBoolean());
    }

    @Test
    @DisplayName("归属校验失败转 ERROR；生成中拒绝写状态命令")
    void ownershipAndRunningGuards() {
        org.mockito.Mockito.doThrow(new BizException(403, "无权访问该会话"))
                .when(sessionService).assertOwned(SID, UID);
        SlashCommandResult owned = run(SID, "/team");
        assertEquals(SlashCommandResult.Kind.ERROR, owned.kind());
        assertEquals("无权访问该会话", owned.text());
        verify(teamWebService, never()).setEnabled(anyString(), anyString(), anyBoolean());

        org.mockito.Mockito.reset(sessionService);
        when(sessionService.sessionById(SID)).thenReturn(session("chat"));
        when(chatRunBus.hasActive(SID)).thenReturn(true);
        SlashCommandResult busy = run(SID, "/team");
        assertEquals(SlashCommandResult.Kind.ERROR, busy.kind());
        assertTrue(busy.text().contains("生成中"));
        verify(teamWebService, never()).setEnabled(anyString(), anyString(), anyBoolean());
    }

    @Test
    @DisplayName("无会话/未知命令/格式不对")
    void parseAndScopeErrors() {
        SlashCommandResult noSession = run(null, "/team");
        assertEquals(SlashCommandResult.Kind.ERROR, noSession.kind());
        assertTrue(noSession.text().contains("请先进入一个会话"));

        SlashCommandResult unknown = run(SID, "/nope");
        assertEquals(SlashCommandResult.Kind.ERROR, unknown.kind());
        assertTrue(unknown.text().contains("未知命令"));

        SlashCommandResult bad = run(SID, "team on");
        assertEquals(SlashCommandResult.Kind.ERROR, bad.kind());
        assertTrue(bad.text().contains("命令格式"));
    }

    @Test
    @DisplayName("别名冲突在构造期失败")
    void aliasConflictFailsFast() {
        SlashCommandDefinition a = new SlashCommandDefinition("a", List.of("dup"), "A", "", "",
                false, false, null, (ctx, args) -> SlashCommandResult.info("a"));
        SlashCommandDefinition b = new SlashCommandDefinition("b", List.of("dup"), "B", "", "",
                false, false, null, (ctx, args) -> SlashCommandResult.info("b"));
        SlashCommandProvider pa = () -> a;
        SlashCommandProvider pb = () -> b;
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> new SlashCommandRegistry(List.of(pa, pb)));
    }

    @Test
    @DisplayName("effects 为空时归一为空 Map")
    void emptyEffectsNormalized() {
        SlashCommandResult r = SlashCommandResult.success("ok", null);
        assertEquals(Map.of(), r.effects());
    }
}
