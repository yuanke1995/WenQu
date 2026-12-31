package com.wenqu.ai.run;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.service.chat.ChatAttachmentService;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserImageService;
import lombok.extern.slf4j.Slf4j;

/** 运行中插话（steer）：身份判定、框架送达、落库与收据。 */
@Slf4j
@Service
public class RunSteerControl {

    private static final int STEER_MAX_CHARS = 800;

    private final SessionEventService sessionEventService;
    private final RunMapper runMapper;
    private final RunSteerSupport steerSupport;

    public RunSteerControl(SessionEventService sessionEventService, RunMapper runMapper,
                           SessionService sessionService, UserImageService userImages,
                           ChatAttachmentService chatAttachments) {
        this.sessionEventService = sessionEventService;
        this.runMapper = runMapper;
        this.steerSupport = new RunSteerSupport(chatAttachments, userImages, sessionService);
    }

    public String steerTurn(String sessionId, String userId, String text, List<String> images,
                            List<com.wenqu.ai.dto.ChatRequest.Attachment> attachments) {
        SteerOutcome outcome = steerTurnDetailed(sessionId, userId, text, images, attachments);
        return outcome == null ? null : outcome.messageId();
    }

    public SteerOutcome steerTurnDetailed(String sessionId, String userId, String text,
                                          List<String> images,
                                          List<com.wenqu.ai.dto.ChatRequest.Attachment> attachments) {
        SteerActor actor = steerActor(sessionId, userId);
        if (actor == null || text == null || text.isBlank()) {
            return null;
        }
        String clean = text.strip();
        String capped = clean.length() > STEER_MAX_CHARS ? clean.substring(0, STEER_MAX_CHARS) + "…" : clean;
        SteerDelivery delivery = steerDelivery;
        if (delivery == null) {
            return null;
        }
        List<String> dataUrls = RunSteerSupport.dataUrls(images);
        List<com.wenqu.ai.dto.ChatRequest.Attachment> atts = attachments == null ? List.of() : attachments;
        String modelText = steerSupport.buildModelText(capped, atts, userId);
        String receiptId = delivery.deliver(userId, sessionId, modelText, dataUrls);
        if (receiptId == null) {
            log.info("[STEER] 插话未被接收（这一轮不在执行中）: session={} 字数={}", sessionId, capped.length());
            return null;
        }
        List<String> imageUrls = steerSupport.persistImages(dataUrls);
        List<Map<String, Object>> attMetas = steerSupport.attachmentMetas(atts, userId);
        String messageId = steerSupport.appendUserMessage(sessionId, capped, imageUrls, attMetas, actor.turnId());
        SteerOutcome outcome = new SteerOutcome(messageId, receiptId, actor.turnId());
        steerSupport.recordReceipt(outcome, capped, imageUrls, attMetas);
        sessionEventService.append(sessionId, actor.userId(), actor.turnId(), "steer", capped);
        return outcome;
    }

    public record SteerOutcome(String messageId, String receiptId, String turnId) {
    }

    private record SteerActor(String turnId, String userId) {
    }

    public String activeTurnOwner(String sessionId) {
        if (sessionId == null) {
            return null;
        }
        RunExecutionRegistry.ActiveRun active = RunExecutionRegistry.get(sessionId);
        if (active != null) {
            return active.userId();
        }
        Run run = runMapper.findActiveBySession(sessionId);
        return run == null ? null : run.getUserId();
    }

    private SteerActor steerActor(String sessionId, String userId) {
        if (sessionId == null || userId == null) {
            return null;
        }
        RunExecutionRegistry.ActiveRun active = RunExecutionRegistry.get(sessionId);
        if (active == null || !userId.equals(active.userId()) || active.stopRequested()) {
            return null;
        }
        return new SteerActor(active.runId(), active.userId());
    }

    public interface SteerDelivery {
        String deliver(String userId, String sessionId, String modelText, List<String> imageDataUrls);
    }

    private volatile SteerDelivery steerDelivery;

    public void bindSteer(SteerDelivery delivery) {
        this.steerDelivery = delivery;
    }
}
