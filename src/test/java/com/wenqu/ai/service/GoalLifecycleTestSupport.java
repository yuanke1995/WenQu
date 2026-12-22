package com.wenqu.ai.service;

import java.time.LocalDateTime;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.mockito.Mockito.mock;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.session.SessionService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;

/** {@link GoalLifecycleLocalTest} 的建库、装配与样本数据辅助。 */
final class GoalLifecycleTestSupport {

    private GoalLifecycleTestSupport() {
    }

    record Ctx(GoalMapper goalMapper, GoalService service, SessionService sessionService, String dbUrl) {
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
        SessionService sessionService = mock(SessionService.class);
        GoalService service = GoalServiceTestFactory.newService(template, goalMapper, roundMapper,
                sessionService);
        return new Ctx(goalMapper, service, sessionService, GoalMysqlTestSupport.dbUrl(db));
    }

    static void dropDatabase(String db) throws Exception {
        GoalMysqlTestSupport.dropDatabase(db);
    }

    static void seedGoal(GoalMapper mapper, String goalId) {
        Goal seed = new Goal();
        seed.setId(goalId);
        seed.setSessionId("s-life");
        seed.setUserId("u-life");
        seed.setObjective("整理材料");
        seed.setStatus(GoalService.RUNNING);
        seed.setPhase("QUEUED");
        seed.setObjectiveVersion(0);
        seed.setTurnCounter(0);
        seed.setUsedTurns(0);
        seed.setUsedTokens(0L);
        seed.setUsedToolCalls(0);
        seed.setUsedMs(0L);
        seed.setAttempt(0);
        seed.setNoProgressRounds(0);
        seed.setRecoveryCount(0);
        seed.setRowVersion(0L);
        seed.setNextRunAt(LocalDateTime.now());
        seed.setCreatedAt(LocalDateTime.now());
        seed.setStartedAt(LocalDateTime.now());
        seed.setContinuationJson(GoalContinuation.of("整理材料").toJson());
        mapper.insert(seed);
    }

    static long goalCountForSession(GoalMapper mapper, String sessionId) {
        return mapper.selectCount(new QueryWrapper<Goal>().eq("session_id", sessionId));
    }

    static String goalUserIdForSession(GoalMapper mapper, String sessionId) {
        return mapper.selectOne(new QueryWrapper<Goal>().eq("session_id", sessionId)).getUserId();
    }

    static String[] rawGoalRow(String dbUrl, String goalId) throws Exception {
        return GoalMysqlTestSupport.goalStatusRow(dbUrl, goalId);
    }
}
