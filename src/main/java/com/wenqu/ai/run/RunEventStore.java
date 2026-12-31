package com.wenqu.ai.run;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.RunEventMapper;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.mapper.RunSnapshotMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.model.RunEvent;
import com.wenqu.ai.model.RunSnapshot;

/** Run 结构事件与快照检查点的存储口（DB 持久回放）；seq 与 token 共用 RunSeqService。 */
@Service
public class RunEventStore {

    private final RunMapper runMapper;
    private final RunEventMapper eventMapper;
    private final RunSnapshotMapper snapshotMapper;
    private final RunSeqService seqService;

    @Autowired
    public RunEventStore(RunMapper runMapper, RunEventMapper eventMapper,
                         RunSnapshotMapper snapshotMapper, RunSeqService seqService) {
        this.runMapper = runMapper;
        this.eventMapper = eventMapper;
        this.snapshotMapper = snapshotMapper;
        this.seqService = seqService;
    }

    /** 单测/无 Redis 场景：退回 DB next_seq 递增。 */
    RunEventStore(RunMapper runMapper, RunEventMapper eventMapper, RunSnapshotMapper snapshotMapper) {
        this(runMapper, eventMapper, snapshotMapper, null);
    }

    /** 拼事件载荷 JSON（偶数个 key/value，按出现顺序）。 */
    public static String kv(String... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(kv[i], kv[i + 1]);
        }
        return JSON.toJSONString(map);
    }

    /** 在已持有 Run 行锁的事务里追加结构事件并推进 next_seq。 */
    public long appendLocked(Run run, String eventType, String payloadJson, LocalDateTime now) {
        long floor = run.getNextSeq() == null ? 0L : run.getNextSeq();
        long seq = seqService == null ? floor + 1L : seqService.next(run.getRunId(), floor);
        insert(run.getRunId(), seq, eventType, payloadJson, now);
        runMapper.advanceNextSeq(run.getRunId(), seq, now);
        run.setNextSeq(Math.max(floor, seq));
        return seq;
    }

    /** 为 token 等非结构事件分配同一序号空间里的下一个序号。 */
    public long allocateSeq(String runId, long floor) {
        return seqService == null ? floor + 1L : seqService.next(runId, floor);
    }

    public long currentNextSeq(String runId) {
        Run run = runId == null ? null : runMapper.findByRunId(runId);
        return run == null || run.getNextSeq() == null ? 0L : run.getNextSeq();
    }

    /** 按槽位写入已分配序号的结构事件（RunEventChannel 用）。 */
    public RunEvent appendAtSeq(String runId, long seq, String eventType, String payloadJson) {
        LocalDateTime now = LocalDateTime.now();
        insert(runId, seq, eventType, payloadJson, now);
        runMapper.advanceNextSeq(runId, seq, now);
        return build(runId, seq, eventType, payloadJson, now);
    }

    private void insert(String runId, long seq, String eventType, String payloadJson, LocalDateTime now) {
        RunEvent event = build(runId, seq, eventType, payloadJson, now);
        eventMapper.insert(event);
    }

    private static RunEvent build(String runId, long seq, String eventType, String payloadJson,
                                  LocalDateTime now) {
        RunEvent event = new RunEvent();
        event.setRunId(runId);
        event.setSeq(seq);
        event.setEventType(eventType == null ? "event" : eventType);
        event.setPayloadJson(payloadJson == null ? "{}" : payloadJson);
        event.setSchemaVersion(1);
        event.setCreatedAt(now);
        return event;
    }

    @Transactional
    public RunEvent append(String runId, String eventType, String payloadJson) {
        Run run = runMapper.lockByRunId(runId);
        if (run == null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        long seq = appendLocked(run, eventType, payloadJson, now);
        return build(runId, seq, eventType, payloadJson, now);
    }

    @Transactional
    public RunSnapshot saveSnapshot(String runId, long seq, String snapshotJson) {
        LocalDateTime now = LocalDateTime.now();
        RunSnapshot snapshot = new RunSnapshot();
        snapshot.setRunId(runId);
        snapshot.setSeq(seq);
        snapshot.setSnapshotJson(snapshotJson);
        snapshot.setCreatedAt(now);
        snapshotMapper.upsert(snapshot);
        if (seq > 0L) {
            runMapper.advanceNextSeq(runId, seq, now);
        }
        return snapshot;
    }

    public RunSnapshot latestSnapshot(String runId) {
        return snapshotMapper.latest(runId);
    }

    public RunSnapshot snapshotAtOrBefore(String runId, long seq) {
        return snapshotMapper.latestAtOrBefore(runId, seq);
    }

    public List<RunEvent> eventsAfter(String runId, long afterSeq) {
        return eventMapper.listAfter(runId, afterSeq);
    }
}
