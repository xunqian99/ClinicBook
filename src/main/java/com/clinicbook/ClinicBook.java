package com.clinicbook;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ClinicBook {
    public static void main(String[] args){ SpringApplication.run(ClinicBook.class,args); }

    @Bean(destroyMethod="shutdown")
    RedissonClient locks(RedisProperties settings) {
        Config c=new Config();
        c.setThreads(4).setNettyThreads(4).useSingleServer()
          .setAddress("redis://"+settings.getHost()+":"+settings.getPort())
          .setDatabase(settings.getDatabase()).setConnectionMinimumIdleSize(1).setConnectionPoolSize(12)
          .setPassword(settings.getPassword()==null || settings.getPassword().isBlank()?null:settings.getPassword());
        return Redisson.create(c);
    }
}
