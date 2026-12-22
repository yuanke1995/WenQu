package com.wenqu.ai.agentx;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.document.DocumentMetaCache;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.document.SourceTypeResolver;
import lombok.RequiredArgsConstructor;

/**
 * 本轮的引用池装配。
 */
@Component
@RequiredArgsConstructor
class WenquAgentxPoolFactory {

    private final ChatRunRuntime runtime;
    private final ConfigService configService;
    private final RerankService rerankService;
    private final KbRetrievalParamService kbRetrievalParams;
    private final ImageUrlSigner imageUrlSigner;
    private final DocumentMetaCache documentMetaCache;
    private final SourceTypeResolver sourceTypeResolver;

    /** 本轮的引用池（编号唯一真源仍是 {@code TurnSourceRegistry}，本类不另写一份）。 */
    public WenquSourcePool newPool(ChatCommand cmd, SseEmitter emitter) {
        return new WenquSourcePool(runtime, configService, rerankService, kbRetrievalParams, imageUrlSigner,
                cmd.getSessionId(), cmd.getQuestion(), emitter, documentMetaCache, sourceTypeResolver);
    }
}
