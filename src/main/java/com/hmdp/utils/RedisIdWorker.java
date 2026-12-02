package com.hmdp.utils;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

@Component
public class RedisIdWorker {

    private static final long BEGIN_TIMESTAMP = 1767225600;

    private final StringRedisTemplate stringRedisTemplate;

    // 位移量，表示时间戳的位数
    private static final int COUNT_BITS = 32;

    public RedisIdWorker(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public long nextId(String keyPrefix) {        // 生成时间戳部分
        LocalDateTime now = LocalDateTime.now();
        long nowSecond = now.toEpochSecond(ZoneOffset.UTC);
        long timestamp = nowSecond - BEGIN_TIMESTAMP;
        // 生成序列号部分
        // 获取当前日期，精确到天（好处1：避免自增相同key的value超过32位上限；好处2：根据key中的日期，方便进行统计）
        String date = now.format(DateTimeFormatter.ofPattern("yyyy:MM:dd"));
        String key;
        if (!keyPrefix.endsWith(":")) {
            key = "incr:" + keyPrefix + ":" + date;
        } else {
            key = "incr:" + keyPrefix + date;
        }
        // 根据key对value（分布式全局ID）做自增长，如果key不存在，则自动创建该key并返回自增后的结果
        long sequence = stringRedisTemplate.opsForValue().increment(key);

        return timestamp << COUNT_BITS | sequence;

    }

}
