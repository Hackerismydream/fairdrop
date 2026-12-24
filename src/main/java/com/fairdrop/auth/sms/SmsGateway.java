package com.fairdrop.auth.sms;

/**
 * 短信通道。实现类不得把验证码写进日志：日志会被收集、转发、长期保存，看得到日志的人就能登录任何账号。
 */
public interface SmsGateway {

    /** 把登录验证码发给这个手机号。发送失败时抛异常。 */
    void sendLoginCode(String phone, String code);

    /**
     * 是否把验证码直接放进发码接口的响应里。只有 dev 环境的实现返回 true，方便本地不接短信也能登录。
     */
    default boolean echoesCodeToClient() {
        return false;
    }
}
