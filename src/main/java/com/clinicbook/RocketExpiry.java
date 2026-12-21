package com.clinicbook;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import javax.annotation.PreDestroy;
import java.util.Map;
import static com.clinicbook.Domain.*;

@Component
@ConditionalOnProperty(name="clinic.mq",havingValue="true")
class RocketExpiry {
    private static final Logger log=LoggerFactory.getLogger(RocketExpiry.class);
    private static final String TOPIC="clinic-hold-expire";
    private final ClientServiceProvider provider=ClientServiceProvider.loadService();
    private final Producer producer;
    private final PushConsumer consumer;
    private final ObjectMapper json;
    RocketExpiry(@Value("${clinic.endpoint}") String endpoint,Handover transfer,ObjectMapper mapper) throws Exception{
        json=mapper;
        ClientConfiguration config=ClientConfiguration.newBuilder().setEndpoints(endpoint).build();
        producer=provider.newProducerBuilder().setClientConfiguration(config).setTopics(TOPIC).build();
        consumer=provider.newPushConsumerBuilder().setClientConfiguration(config)
            .setConsumerGroup("clinicbook-expiry").setConsumptionThreadCount(4)
            .setSubscriptionExpressions(Map.of(TOPIC,FilterExpression.SUB_ALL))
            .setMessageListener(m->{
                try {
                    var body=m.getBody();byte[] data=new byte[body.remaining()];body.get(data);
                    var e=json.readValue(data,Expiry.class);
                    boolean changed=transfer.expire(e);
                    log.info("MQ expiry event={} hold={} advanced={}",e.eventId(),e.hold(),changed);
                    return ConsumeResult.SUCCESS;
                }catch(Exception ex){
                    log.warn("Retry expiry message={} reason={}",m.getMessageId(),ex.getClass().getSimpleName());
                    return ConsumeResult.FAILURE;
                }
            }).build();
    }
    void send(Expiry e) throws Exception{
        var m=provider.newMessageBuilder().setTopic(TOPIC).setKeys(e.hold()).setDeliveryTimestamp(e.expires())
            .setBody(json.writeValueAsBytes(e)).build();
        producer.send(m);
    }
    @PreDestroy void close() throws Exception{
        try{consumer.close();}finally{producer.close();}
    }
}
