package com.wenqu.ai.service;

import java.time.LocalDateTime;
import java.util.UUID;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.mockito.Mockito.mock;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.session.SessionService;

/** {@link GoalTurnGuardLocalTest} 的建库、装配与样本数据辅助。 */
final class GoalTurnGuardTestSupport {

    private GoalTurnGuardTestSupport() {
    }

    record Ctx(GoalMapper goalMapper, GoalRoundMapper roundMapper, GoalService service) {
    }

    static boolean canConnect() {
        return GoalMysqlTestSupport.canConnect();
    }

    static Ctx open(String db) throws Exception {
        GoalMysqlTestSupport.createDatabase(db);
        GoalMysqlTestSupport.migrate(db);
        DriverManagerDataSource ds = GoalMysqlTestSupport.dataSource(db);
        SqlSessionTemplate template = GoalMysqlTestSupport.template(ds);
        GoalMapper goalMapper = template.getMapper(GoalMapper.class);
        GoalRoundMapper roundMapper = template.getMapper(GoalRoundMapper.class);
        GoalService service = GoalServiceTestFactory.newService(template, goalMapper, roundMapper,
                mock(SessionService.class));
        return new Ctx(goalMapper, roundMapper, service);
    }

    static void dropDatabase(String db) throws Exception {
        GoalMysqlTestSupport.dropDatabase(db);
    }

    static String seedGoal(GoalMapper mapper, String sessionId, String status, String phase) {
        String id = UUID.randomUUID().toString().replace("-", "");
        Goal g = new Goal();
        g.setId(id);
        g.setSessionId(sessionId);
        g.setUserId("u-guard");
        g.setObjective("整理材料");
        g.setStatus(status);
        g.setPhase(phase);
        g.setObjectiveVersion(0);
        g.setTurnCounter(0);
        g.setUsedTurns(0);
        g.setUsedTokens(0L);
        g.setUsedToolCalls(0);
        g.setUsedMs(0L);
        g.setAttempt(0);
        g.setNoProgressRounds(0);
        g.setRecoveryCount(0);
        g.setRowVersion(0L);
        g.setNextRunAt(LocalDateTime.now().minusSeconds(1));
        g.setCreatedAt(LocalDateTime.now());
        g.setStartedAt(LocalDateTime.now());
        g.setContinuationJson(GoalContinuation.of("整理材料").toJson());
        g.setLeaseOwner("owner-test");
        g.setLeaseUntil(LocalDateTime.now().plusMinutes(5));
        mapper.insert(g);
        return id;
    }

    static void seedRunningRound(GoalRoundMapper mapper, String goalId, String turnId) {
        GoalRound r = new GoalRound();
        r.setGoalId(goalId);
        r.setN(1);
        r.setStatus(GoalRound.RUNNING);
        r.setTurnId(turnId);
        r.setStartedAt(LocalDateTime.now());
        r.setUsedTokens(0L);
        r.setUsedMs(0L);
        r.setUsedToolCalls(0);
        r.setCreatedAt(LocalDateTime.now());
        mapper.insert(r);
    }
}
