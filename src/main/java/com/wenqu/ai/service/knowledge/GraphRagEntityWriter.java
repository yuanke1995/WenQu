package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.common.BizException;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.GraphEntityMapper;
import com.wenqu.ai.mapper.GraphTripleMapper;
import com.wenqu.ai.model.GraphEntity;
import com.wenqu.ai.model.GraphTriple;
import com.wenqu.ai.model.Knowledge;
import org.springframework.dao.DuplicateKeyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * GraphRAG 实体/三元组写入协作者：三元组入库、实体 upsert 与别名维护。
 *
 * <p>从 {@link GraphRagService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
public class GraphRagEntityWriter {

    private static final Logger LOG = LoggerFactory.getLogger(GraphRagService.class);

    private final GraphEntityMapper entityMapper;
    private final GraphTripleMapper tripleMapper;

    public GraphRagEntityWriter(GraphEntityMapper entityMapper, GraphTripleMapper tripleMapper) {
        this.entityMapper = entityMapper;
        this.tripleMapper = tripleMapper;
    }

    /** 实体 upsert + 三元组入库（唯一键幂等），返回是否新增成功 */
    boolean saveTriple(String kbId, Knowledge chunk, GraphRagService.RawTriple t) {
        try {
            GraphEntity subject = upsertEntity(kbId, t.subject(), t.subjectType());
            GraphEntity object = upsertEntity(kbId, t.object(), t.objectType());
            GraphTriple triple = new GraphTriple();
            triple.setId(UUID.randomUUID().toString());
            triple.setKbId(kbId);
            triple.setSubjectId(subject.getId());
            triple.setPredicate(t.predicate());
            triple.setObjectId(object.getId());
            triple.setChunkId(chunk.getId());
            triple.setDocId(chunk.getDocId());
            triple.setCreateTime(LocalDateTime.now());
            tripleMapper.insert(triple);
            return true;
        } catch (DuplicateKeyException e) {
            return false;   // 同库同主谓客已存在（幂等）
        } catch (Exception e) {
            LOG.warn("[GRAPH] 三元组入库失败: {}", e.getMessage());
            return false;
        }
    }

    /** 实体 upsert：归一命中复用（mention+1，新写法进 aliases），否则新建；类型可补全但不被泛化覆盖 */
    private GraphEntity upsertEntity(String kbId, String rawName, String rawType) {
        String norm = GraphRagTripleCodec.normalize(rawName);
        if (norm.isEmpty()){ throw new BizException("实体归一后为空"); }
        String type = GraphRagTripleCodec.canonicalType(rawType);
        GraphEntity existing = entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKbId, kbId).eq(GraphEntity::getNameNorm, norm).last("LIMIT 1"));
        if (existing != null) {
            existing.setMentionCount((existing.getMentionCount() == null ? 0 : existing.getMentionCount()) + 1);
            if (!existing.getName().equals(rawName)){ appendAlias(existing, rawName); }
            // 存量实体可能没有类型：后续抽取给出明确类型时补上；已有明确类型不被「其他」覆盖
            String oldType = existing.getType();
            if ((oldType == null || oldType.isBlank() || "其他".equals(oldType)) && !"其他".equals(type)) {
                existing.setType(type);
            }
            entityMapper.updateById(existing);
            return existing;
        }
        GraphEntity e = new GraphEntity();
        e.setId(UUID.randomUUID().toString());
        e.setKbId(kbId);
        e.setName(rawName.length() > 128 ? rawName.substring(0, 128) : rawName);
        e.setNameNorm(norm.length() > 128 ? norm.substring(0, 128) : norm);
        e.setType(type);
        e.setMentionCount(1);
        e.setCreateTime(LocalDateTime.now());
        try {
            entityMapper.insert(e);
            return e;
        } catch (DuplicateKeyException ex) {
            // 并发下另一线程先建了：回查
            return entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                    .eq(GraphEntity::getKbId, kbId).eq(GraphEntity::getNameNorm, norm).last("LIMIT 1"));
        }
    }

    /** 复用实体时把新写法并进别名列表（上限 8 条，JSON 限长 1000）。 */
    private void appendAlias(GraphEntity e, String alias) {
        try {
            List<String> aliases = e.getAliases() == null || e.getAliases().isBlank()
                    ? new ArrayList<>() : new ArrayList<>(JSON.parseArray(e.getAliases(), String.class));
            String trimmed = alias.length() > 64 ? alias.substring(0, 64) : alias;
            if (!aliases.contains(trimmed)) {
                if (aliases.size() >= 8){ aliases.remove(0); }// 别名数量上限，防无限膨胀// 别名数量上限，防无限膨胀
                aliases.add(trimmed);
                String json = JSON.toJSONString(aliases);
                e.setAliases(json.length() > 1000 ? json.substring(0, 1000) : json);
            }
        } catch (Exception ignored) {
        }
    }

    /** 按知识块删除其三元组（对账清理用）。 */
    void deleteTriplesByChunk(String chunkId) {
        tripleMapper.delete(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getChunkId, chunkId));
    }
}
