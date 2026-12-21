package com.clinicbook;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.*;
import static com.clinicbook.Domain.*;

@Component
class WeChat {
    private static final String HOST="https://api.weixin.qq.com";
    private final RestTemplate client;
    @Value("${clinic.appid}") String app="";
    @Value("${clinic.secret}") String secret="";
    @Value("${clinic.template}") String template;
    @Value("${clinic.fields}") String fields;
    WeChat(RestTemplateBuilder builder) {
        client=builder.setConnectTimeout(Duration.ofSeconds(3)).setReadTimeout(Duration.ofSeconds(5)).build();
    }
    String login(String code){
        require(code!=null&&!code.isBlank(),"WX_CODE_REQUIRED");
        if(app.isBlank()||secret.isBlank())throw new Failure(503,"WECHAT_NOT_CONFIGURED");
        try {
            JsonNode result=client.getForObject(HOST+"/sns/jscode2session?appid={app}&secret={secret}&js_code={code}&grant_type=authorization_code",
                JsonNode.class,app,secret,code);
            if(result==null||result.path("openid").asText().isBlank())throw new Failure(401,"WECHAT_LOGIN_FAILED");
            return result.get("openid").asText();
        } catch(RestClientException ex){throw new Failure(503,"WECHAT_UNAVAILABLE");}
    }
    private String token;
    private long validUntil;
    synchronized String accessToken(){
        if(validUntil>System.currentTimeMillis())return token;
        JsonNode r=client.getForObject(HOST+"/cgi-bin/token?grant_type=client_credential&appid={app}&secret={secret}",
            JsonNode.class,app,secret);
        if(r==null||!r.hasNonNull("access_token"))throw new Failure(503,"WX_TOKEN");
        token=r.get("access_token").asText();
        validUntil=System.currentTimeMillis()+Math.max(0,r.path("expires_in").asLong()-120)*1000;
        return token;
    }
    void send(String openid,long expires){
        String[] keys=fields.split(",");
        var deadline=local(expires).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        var data=Map.of(keys[0],Map.of("value","候补已留号，请及时确认"),keys[1],Map.of("value",deadline));
        var payload=Map.of("touser",openid,"template_id",template,"page","pages/index/index","data",data);
        JsonNode r=client.postForObject(HOST+"/cgi-bin/message/subscribe/send?access_token={token}",payload,JsonNode.class,accessToken());
        if(r==null||r.path("errcode").asInt(-1)!=0)throw new Failure(503,"WX_SEND");
    }
}
