package com.hmdp.service.impl;

import cn.hutool.core.lang.UUID;
import com.hmdp.service.ILock;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * Redis分布式锁
 */
public class SimpleRedisLock implements ILock {

    // 锁key的业务名称
    private final String name;

    private final StringRedisTemplate stringRedisTemplate;

    // 锁key的统一前缀
    private static final String KEY_PREFIX = "lock:";
    // 锁value = "UUID-ThreadId"，ID_PREFIX用于区分不同JVM，线程唯一标识用于区分不同服务
    // 因为这里锁是final的静态常量，仅在项目启动时随着该类加载，而去初始化该变量，UUID只会被初始化一次，所以当前服务器JVM拿到的ID_PREFIX都一样
    private static final String ID_PREFIX = UUID.randomUUID().toString(true) + "-";
    // RedisScript接口实现类
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT;

    // 静态代码块初始化加载脚本
    static {
        UNLOCK_SCRIPT = new DefaultRedisScript<>();
        UNLOCK_SCRIPT.setLocation(new ClassPathResource("script/unlock.lua"));
        UNLOCK_SCRIPT.setResultType(Long.class);
    }


    public SimpleRedisLock(String name, StringRedisTemplate stringRedisTemplate) {
        this.name = name;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /**
     * 尝试获取锁
     *
     * @param timeoutSec 锁持有的超时时间，过期后自动释放
     * @return true代表获取锁成功; false代表获取锁失败
     */
    @Override
    public boolean tryLock(long timeoutSec) {
        // 获取当前JVM内部的当前线程id
        String threadId = ID_PREFIX + Thread.currentThread().getId();   // 锁value = "UUID-ThreadId"
        // 尝试获取锁
        Boolean success = stringRedisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + name, threadId, timeoutSec, TimeUnit.SECONDS);
        // 拆箱判断
        return Boolean.TRUE.equals(success);
    }

    /**
     * 调用lua脚本释放锁
     */
    @Override
    public void unlock() {
        // Redis调用Lua脚本
        stringRedisTemplate.execute(
                UNLOCK_SCRIPT,
                Collections.singletonList(KEY_PREFIX + name),
                ID_PREFIX + Thread.currentThread().getId()
        );
    }
}
