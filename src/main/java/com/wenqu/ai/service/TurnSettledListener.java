package com.wenqu.ai.service;

import com.wenqu.ai.agent.chat.ChatCommand;

/**
 * 一轮对话收口事件的监听契约。
 * <p>由 {@link TurnNotifyService} 实现；参数列表较长，抽成契约后实现类以 {@code @Override} 标注，
 * 调用方保持既有签名不变。
 */
interface TurnSettledListener {

    void onTurnSettled(ChatCommand cmd, String turnId, long machineMs, int steps,
                       boolean stopped, boolean awaiting, String failure,
                       boolean hasBody, boolean goalTurn);
}