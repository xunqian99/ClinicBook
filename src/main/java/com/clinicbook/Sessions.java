package com.clinicbook;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;
import javax.servlet.http.*;
import java.time.Duration;
import java.security.SecureRandom;
import java.util.*;
import static com.clinicbook.Domain.*;

@Component
class Sessions implements HandlerInterceptor, WebMvcConfigurer {
    final StringRedisTemplate redis;
    final IdentityMapper users;
    @Value("${clinic.demo}") boolean demo;
    final SecureRandom random=new SecureRandom();
    private static final DefaultRedisScript<Long> CONSUME=new DefaultRedisScript<>(
        "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1]) end return 0",Long.class);
    Sessions(StringRedisTemplate redis,IdentityMapper users){this.redis=redis;this.users=users;}
    public void addInterceptors(InterceptorRegistry r) {
        r.addInterceptor(this).addPathPatterns("/api/**")
         .excludePathPatterns("/api/auth/code","/api/auth/login","/api/auth/wechat","/api/catalog","/api/schedule");
    }
    public boolean preHandle(HttpServletRequest req,HttpServletResponse res,Object h) {
        String key="cb:session:"+req.getHeader("Authorization");
        String value=redis.opsForValue().getAndExpire(key,Duration.ofMinutes(2));
        if(value==null)throw new Failure(401,"LOGIN_REQUIRED");
        String[] parts=value.split("/");
        if(parts[2].equals("wechat"))redis.expire(key,Duration.ofMinutes(30));
        Actor actor=new Actor(Long.parseLong(parts[0]),Boolean.parseBoolean(parts[1]));
        var pattern=req.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if(String.valueOf(pattern).startsWith("/api/admin/"))permit(actor.admin());
        req.setAttribute("actor",actor);
        res.setHeader("Cache-Control","no-store");
        return true;
    }
    Map<String,Object> token(Actor actor,String channel) {
        String token=id();
        redis.opsForValue().set("cb:session:"+token,actor.id()+"/"+actor.admin()+"/"+channel,
            Duration.ofMinutes(channel.equals("wechat")?30:2));
        return Map.of("token",token,"account",actor.id(),"admin",actor.admin());
    }
    String issue(String key) {
        String code=String.format("%06d",random.nextInt(1000000));
        redis.opsForValue().set("cb:code:"+key,code,Duration.ofMinutes(2));return code;
    }
    void verify(String key,String code) {
        permit(code!=null && code.matches("[0-9]{6}") && Long.valueOf(1L).equals(
            redis.execute(CONSUME,List.of("cb:code:"+key),code)));
    }
    void access(Actor actor,long patient){permit(!actor.admin()&&users.bound(actor.id(),patient)>0);}
}
