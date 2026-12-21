package com.clinicbook;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class BoundaryTest {
    @Test void onlyHalfOpenBookingWindowIsValid(){
        var window=new Domain.Period(1,1,40,50,10,30,40,1,"PUBLISHED",0);
        assertThat(window.active(9)).isFalse();
        assertThat(window.active(10)).isTrue();
        assertThat(window.active(29)).isTrue();
        assertThat(window.active(30)).isFalse();
    }

    @Test void wxExchangeAndNotificationUseServerSessionAndMinimumPayload(){
        var server=new AtomicReference<MockRestServiceServer>();
        WeChat wx=new WeChat(new RestTemplateBuilder().additionalCustomizers(t->server.set(MockRestServiceServer.createServer(t))));
        assertThatThrownBy(()->wx.login("example")).hasMessage("WECHAT_NOT_CONFIGURED");
        wx.app="demo";wx.secret="fixture";wx.template="notice";wx.fields="thing1,time2";
        var mock=server.get();
        mock.expect(requestTo("https://api.weixin.qq.com/sns/jscode2session?appid=demo&secret=fixture&js_code=example&grant_type=authorization_code"))
            .andRespond(withSuccess("{\"openid\":\"recipient\"}",MediaType.APPLICATION_JSON));
        mock.expect(requestTo("https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid=demo&secret=fixture"))
            .andRespond(withSuccess("{\"access_token\":\"test\",\"expires_in\":7200}",MediaType.APPLICATION_JSON));
        for(int i=0;i<2;i++)
            mock.expect(requestTo("https://api.weixin.qq.com/cgi-bin/message/subscribe/send?access_token=test"))
                .andExpect(content().json("""
                    {"touser":"recipient","template_id":"notice","page":"pages/index/index",
                    "data":{"thing1":{"value":"候补已留号，请及时确认"},"time2":{"value":"1970-01-01 08:05"}}}
                    """,true))
                .andRespond(withSuccess(i==0?"{\"errcode\":43101}":"{\"errcode\":0}",MediaType.APPLICATION_JSON));
        String open=wx.login("example");
        assertThatThrownBy(()->wx.send(open,300000)).hasMessage("WX_SEND");
        wx.send(open,300000);
        mock.verify();
    }
}
