package com.fairdrop.ai.application;

public interface LlmGateway {
    /** 调用方先提交自己的事务。同键复用已有结果；非 OK 状态由业务决定如何降级。 */
    LlmResult call(LlmRequest request);
}
