package com.wenqu.ai.service.model;

import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.service.model.ModelRegistryService.ModelRoute;
import com.wenqu.ai.vo.provider.ProviderReasoningDialectVo;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 思考档位与推理参数的转发门面：把推理映射表与宿主读取口接起来。
 *
 * <p>从 {@link ModelRegistryService} 拆出，保持既有调用点零改动。</p>
 */
class ModelReasoningFacade {

    private final ModelReasoningCatalog catalog = new ModelReasoningCatalog();
    private final ModelReasoningCatalog.Host host;

    ModelReasoningFacade(Function<String, ModelInfo> modelInfoOf,
                         Function<ModelInfo, List<String>> reasoningLevelsOf,
                         Function<String, ModelRoute> resolveReference,
                         Function<ModelRoute, ModelInfo> modelByRef) {
        this.host = new ModelReasoningCatalog.Host() {
            @Override
            public ModelInfo modelInfoOf(String ref) {
                return modelInfoOf.apply(ref);
            }

            @Override
            public List<String> reasoningLevelsOf(ModelInfo mi) {
                return reasoningLevelsOf.apply(mi);
            }

            @Override
            public ModelRoute resolveReference(String ref) {
                return resolveReference.apply(ref);
            }

            @Override
            public ModelInfo modelByRef(ModelRoute r) {
                return modelByRef.apply(r);
            }
        };
    }

    List<ProviderReasoningDialectVo> reasoningDialectCatalog() {
        return catalog.reasoningDialectCatalog();
    }

    Map<String, Object> reasoningExtraBody(String ref, String level, boolean thinkingOn) {
        return catalog.reasoningExtraBody(host, ref, level, thinkingOn);
    }

    Map<String, Object> reasoningOffBody(String ref) {
        return catalog.reasoningOffBody(host, ref);
    }

    String reasoningEffortValue(String ref, String level, boolean thinkingOn) {
        return catalog.reasoningEffortValue(host, ref, level, thinkingOn);
    }

    String referenceThinking(String modelValue) {
        return catalog.referenceThinking(host, modelValue);
    }
}
