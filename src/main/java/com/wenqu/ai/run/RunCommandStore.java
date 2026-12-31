package com.wenqu.ai.run;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.wenqu.ai.mapper.RunCommandMapper;
import com.wenqu.ai.model.RunCommand;
import lombok.RequiredArgsConstructor;

/** 通用命令收件箱存储口（answer/stop/steer/resume，按 owner 寻址）。 */
@Service
@RequiredArgsConstructor
public class RunCommandStore {

    private final RunCommandMapper commandMapper;

    /** 幂等写命令：同幂等键已存在时返回既有命令。 */
    @Transactional
    public RunCommand enqueue(RunCommand command) {
        if (command.getIdempotencyKey() != null) {
            RunCommand existed = commandMapper.findByIdempotency(command.getOwnerType(), command.getOwnerId(),
                    command.getKind(), command.getIdempotencyKey());
            if (existed != null) {
                return existed;
            }
        }
        if (command.getId() == null || command.getId().isBlank()) {
            command.setId(UUID.randomUUID().toString().replace("-", ""));
        }
        if (command.getOwnerType() == null || command.getOwnerType().isBlank()) {
            command.setOwnerType(RunStateService.OWNER_RUN);
        }
        if (command.getStatus() == null || command.getStatus().isBlank()) {
            command.setStatus("PENDING");
        }
        if (command.getCreatedAt() == null) {
            command.setCreatedAt(LocalDateTime.now());
        }
        commandMapper.insert(command);
        return command;
    }

    /** 在已开事务里直接插入（answer 同事务路径）。 */
    public void insert(RunCommand command) {
        commandMapper.insert(command);
    }

    public List<RunCommand> pending(String ownerType, String ownerId) {
        return commandMapper.listPending(ownerType, ownerId);
    }

    @Transactional
    public RunCommand lockNextPending(String ownerType, String ownerId) {
        List<RunCommand> pending = commandMapper.listPending(ownerType, ownerId);
        if (pending.isEmpty()) {
            return null;
        }
        return commandMapper.lockPending(pending.get(0).getId());
    }

    @Transactional
    public boolean consume(String commandId) {
        return commandMapper.consume(commandId, LocalDateTime.now()) > 0;
    }

    @Transactional
    public int cancelPending(String ownerType, String ownerId) {
        return commandMapper.cancelPending(ownerType, ownerId, LocalDateTime.now());
    }

    public RunCommand findByIdempotency(String ownerType, String ownerId, String kind, String idempotencyKey) {
        return commandMapper.findByIdempotency(ownerType, ownerId, kind, idempotencyKey);
    }
}
