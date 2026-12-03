package com.fairdrop.auth.sms;

import com.aliyun.dysmsapi20170525.Client;
import com.aliyun.dysmsapi20170525.models.SendSmsRequest;
import com.fairdrop.common.BizException;

record AliyunSmsGateway(Client client, String signature, String template) implements SmsGateway {
    @Override
    public void sendLoginCode(String phone, String code) {
        var request = new SendSmsRequest().setPhoneNumbers(phone).setSignName(signature)
                .setTemplateCode(template).setTemplateParam("{\"code\":\"" + code + "\"}");
        try {
            var response = client.sendSms(request);
            if (response != null && response.body != null && "OK".equals(response.body.code)) return;
        } catch (Exception ignored) {
            // Provider exceptions may include the signed request and the verification code.
        }
        throw BizException.serviceUnavailable("SMS_SEND_FAILED", "短信服务暂不可用，请稍后重试");
    }
}
