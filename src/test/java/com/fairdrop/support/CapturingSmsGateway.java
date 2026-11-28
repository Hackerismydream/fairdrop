package com.fairdrop.support;

import com.fairdrop.auth.sms.SmsGateway;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 测试用短信通道：记下每个手机号最近一次的验证码，不回显、不打日志。 */
public class CapturingSmsGateway implements SmsGateway {

    private final Map<String, String> lastCodes = new ConcurrentHashMap<>();

    @Override
    public void sendLoginCode(String phone, String code) {
        lastCodes.put(phone, code);
    }

    public String lastCodeFor(String phone) {
        return lastCodes.get(phone);
    }
}
