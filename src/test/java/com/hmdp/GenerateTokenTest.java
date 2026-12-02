package com.hmdp;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.lang.UUID;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.User;
import com.hmdp.service.IUserService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.annotation.Resource;
import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.LOGIN_USER_KEY;
import static com.hmdp.utils.RedisConstants.LOGIN_USER_TTL;

@SpringBootTest
public class GenerateTokenTest {

    @Resource
    private IUserService userService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Test
    public void generateToken() throws IOException {
        // 数据库查询1000个用户信息
        List<User> userList = userService.list(new QueryWrapper<User>().last("limit 1000"));
        // 创建字符输出流准备写入token到文件
        BufferedWriter br = new BufferedWriter(new FileWriter("D:\\Project\\hmdianping\\tokens.txt"));
        for (User user : userList) {
            // 随机生成Token作为登录令牌
            String token = UUID.randomUUID().toString(true);
            // 将UserDTO转为HashMap存储（与登录逻辑一致，避免把 password 等敏感字段写入 Redis）
            UserDTO userDTO = BeanUtil.copyProperties(user, UserDTO.class);
            // 将UserDTO转为HashMap存储
            Map<String, Object> userMap = BeanUtil.beanToMap(userDTO, new HashMap<>(),
                    CopyOptions.create()
                            .setIgnoreNullValue(true)
                            .setFieldValueEditor((fieldName, fieldValue) -> fieldValue.toString()));
            // 保存用户token到redis，设置token有效期
            String tokenKey = LOGIN_USER_KEY + token;
            stringRedisTemplate.opsForHash().putAll(tokenKey, userMap);
            stringRedisTemplate.expire(tokenKey, LOGIN_USER_TTL, TimeUnit.MINUTES);
            // 写入token到文件
            br.write(token);
            br.newLine();
            br.flush();
        }
    }
}

