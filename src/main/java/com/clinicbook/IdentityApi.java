package com.clinicbook;

import org.springframework.web.bind.annotation.*;
import java.util.*;
import static java.util.Map.of;
import static com.clinicbook.Domain.*;

@RestController
@RequestMapping("/api")
class IdentityApi {
    final Sessions sessions;
    final IdentityMapper users;
    final WeChat wechat;
    IdentityApi(Sessions s,IdentityMapper u,WeChat w){sessions=s;users=u;wechat=w;}
    record Login(String phone,String code){}
    record Target(long accountId){}
    @PostMapping("/auth/code")
    Map<String,String> code(@RequestBody Login login){
        permit(sessions.demo);
        require(login.phone()!=null && login.phone().matches("1[0-9]{10}"),"INVALID_PHONE");
        found(users.phone(login.phone()));
        return of("code",sessions.issue("login:"+login.phone()));
    }
    @PostMapping("/auth/login")
    Map<String,Object> login(@RequestBody Login login){
        permit(sessions.demo);
        sessions.verify("login:"+login.phone(),login.code());
        return sessions.token(found(users.phone(login.phone())),"kiosk");
    }
    @PostMapping("/auth/wechat")
    Map<String,Object> wx(@RequestBody Login login){
        String open=wechat.login(login.code());
        users.createWechat(open);
        return sessions.token(found(users.wechat(open)),"wechat");
    }
    @PostMapping("/auth/logout")
    Object logout(@RequestHeader("Authorization") String token){
        sessions.redis.delete("cb:session:"+token);
        return of("ok",true);
    }
    @GetMapping("/patients")
    Object list(@RequestAttribute Actor actor){return of("items",actor.admin()?List.of():users.patients(actor.id()));}
    @GetMapping("/patients/{patient}/delegates")
    Object delegates(@RequestAttribute Actor actor,@PathVariable long patient){
        permit(Objects.equals(actor.id(),users.owner(patient)));
        return of("items",users.delegates(patient));
    }
    @PostMapping("/patients/{patient}/invite")
    Object invite(@RequestAttribute Actor actor,@PathVariable long patient){
        permit(Objects.equals(actor.id(),users.owner(patient)));
        return of("code",sessions.issue("bind:"+patient));
    }
    @PostMapping("/patients/{patient}/bind")
    Object bind(@RequestAttribute Actor actor,@PathVariable long patient,@RequestBody Login code){
        permit(!actor.admin());
        found(users.owner(patient));
        sessions.verify("bind:"+patient,code.code());
        users.bind(actor.id(),patient);
        return list(actor);
    }
    @PostMapping("/patients/{patient}/revoke")
    Object revoke(@RequestAttribute Actor actor,@PathVariable long patient,@RequestBody Target target){
        permit(target.accountId()!=actor.id() && Objects.equals(users.owner(patient),actor.id()));
        users.revoke(target.accountId(),patient);
        return of("ok",true);
    }
}
