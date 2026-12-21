package com.wenqu.ai.service;

import java.lang.reflect.Field;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.service.workflow.WorkflowEngine;
import com.wenqu.ai.service.workflow.WorkflowValidator;

/**
 * 工作流节点类型清单的一致性守卫。
 * <p>节点类型在两处登记：{@link WorkflowValidator#KNOWN_TYPES}（校验）与
 * {@link WorkflowEngine#EXECUTABLE}（编译执行）；路由器集合在两处也有副本。
 * 新增节点类型若只改一处，会出现「校验放行但编译不认」或「两处路由口径漂移」的静默错位。
 * 本测试钉住两个不变量：可执行集 ⊆ 已知集；路由器集合两处相等。
 * <p>游客安全集 {@code GUEST_SAFE_NODES} 是独立的安全子集语义，不参与本对账。
 */
class WorkflowNodeRegistryConsistencyTest {

    @SuppressWarnings("unchecked")
    private static Set<String> staticSet(Class<?> owner, String field) throws Exception {
        Field f = owner.getDeclaredField(field);
        f.setAccessible(true);
        return (Set<String>) f.get(null);
    }

    private static java.util.Collection<String> executable() {
        return WorkflowEngine.EXECUTABLE;
    }

    @Test
    void executableTypesAreAllKnown() {
        Set<String> known = WorkflowValidator.KNOWN_TYPES;
        for (String type : executable()) {
            assertTrue(known.contains(type), "可执行节点类型 " + type + " 未登记进 WorkflowValidator.KNOWN_TYPES");
        }
    }

    @Test
    void routerTypesMatchBetweenValidatorAndEngine() throws Exception {
        Set<String> validator = staticSet(WorkflowValidator.class, "ROUTER_TYPES");
        Set<String> engine = staticSet(WorkflowEngine.class, "ROUTER_TYPES");
        assertTrue(validator.equals(engine),
                "路由器节点集合漂移：Validator=" + validator + " Engine=" + engine);
    }
}
