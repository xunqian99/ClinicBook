package com.clinicbook;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.autoconfigure.data.redis.ClientResourcesBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.EnableScheduling;
import io.lettuce.core.resource.Delay;
import java.util.concurrent.TimeUnit;

@SpringBootApplication
@EnableScheduling
public class ClinicBook {
    public static void main(String[] args){ SpringApplication.run(ClinicBook.class,args); }

    @Bean
    ClientResourcesBuilderCustomizer reconnectDelay(){
        return builder->builder.reconnectDelay(Delay.equalJitter(100,2000,100,TimeUnit.MILLISECONDS));
    }

    @Lazy
    @Bean(destroyMethod="shutdown")
    RedissonClient locks(RedisProperties settings) {
        Config c=new Config();
        c.setThreads(4).setNettyThreads(4).useSingleServer()
          .setAddress("redis://"+settings.getHost()+":"+settings.getPort())
          .setConnectTimeout(1000).setTimeout(1000).setRetryAttempts(1).setRetryInterval(200)
          .setDatabase(settings.getDatabase()).setConnectionMinimumIdleSize(1).setConnectionPoolSize(12)
          .setPassword(settings.getPassword()==null || settings.getPassword().isBlank()?null:settings.getPassword());
        return Redisson.create(c);
    }
}
