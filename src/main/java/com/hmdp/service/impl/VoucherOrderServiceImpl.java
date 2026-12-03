package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.hmdp.utils.RedisConstants.LOCK_SECKILL_KEY;
import static com.hmdp.utils.RedisConstants.SECKILL_VOUCHER_ORDER;

/**
 * 优惠券订单Service实现类
 */
@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {
    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RedisIdWorker redisIDWorker;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private RedissonClient redissonClient;
    // RedisScript接口实现类
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;

    // 静态代码块初始化加载脚本
    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("script/seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    // 阻塞队列特点：当一个线程尝试从队列中获取元素，没有元素，线程就会被阻塞，直到队列中有元素，线程才会被唤醒，并去获取元素
    private final BlockingQueue<VoucherOrder> orderTasks = new ArrayBlockingQueue<>(1024 * 1024);
    // 线程池
    private static final ExecutorService SECKILL_ORDER_EXECUTOR = Executors.newSingleThreadExecutor();

    @PostConstruct  // 在类初始化时执行该方法
    private void init() {
        // 启动线程池，执行任务
        SECKILL_ORDER_EXECUTOR.submit(new VoucherOrderHandler());
    }

    // 线程任务内部类
    private class VoucherOrderHandler implements Runnable {
        // 线程任务: 不断从阻塞队列中获取订单信息
        @Override
        public void run() {
            while (true) {
                try {
                    // take()方法：从阻塞队列中获取元素，如果队列为空，线程会被阻塞，直到队列中有元素，线程才会被唤醒，并去获取元素
                    VoucherOrder voucherOrder = orderTasks.take();
                    // 创建订单
                    handleVoucherOrder(voucherOrder);
                } catch (Exception e) {
                    log.error("处理订单异常", e);
                }
            }
        }
    }

    private void handleVoucherOrder(VoucherOrder voucherOrder) {
        // 从订单信息里获取用户id（从线程池中取出的是一个全新线程，不是主线程，所以不能从UserHolder中获取用户信息）
        Long userId = voucherOrder.getUserId();
        // 创建锁对象(可重入)，指定锁的名称
        RLock lock = redissonClient.getLock(LOCK_SECKILL_KEY + SECKILL_VOUCHER_ORDER + userId);
        // 尝试获取锁，空参默认失败不等待，失败直接返回
        boolean isLock = lock.tryLock();
        // 获取锁失败，返回错误或重试（这里理论上不需要再做加锁和判断，因为抢单环节的lua脚本已经保证了业务执行的原子性，不允许重复下单）
        if (!isLock) {
            log.error("不允许重复下单，一个人只允许下一单！");
            return;
        }
        try {
            // 将创建的秒杀券订单异步写入数据库
            proxy.createSecKillVoucherOrder(voucherOrder);
        } finally {
            // 释放锁
            lock.unlock();
        }
    }

    // 事务代理对象
    private IVoucherOrderService proxy;

    /**
     * 秒杀下单优惠券（Redis分布式锁+异步秒杀优化）
     *
     * @param voucherId 优惠券id
     * @return 下单id
     */
    @Override
    public Result seckillVoucher(Long voucherId) {
        // 获取用户id
        Long userId = UserHolder.getUser().getId();
        // 执行Lua脚本
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(), userId.toString()
        );
        // 判断结果是否为0
        int r = result.intValue();
        if (r != 0) {
            // 不为0，表示没有购买资格
            return Result.fail(r == 1 ? "库存不足" : "不能重复下单");
        }
        // 为0，表示有购买资格，把下单信息保存到阻塞队列
        long orderId = redisIDWorker.nextId(SECKILL_VOUCHER_ORDER);
        // 创建订单（包括订单id，用户id，秒杀券id）
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(orderId);  // 订单id
        voucherOrder.setUserId(userId);   // 用户id
        voucherOrder.setVoucherId(voucherId);   // 秒杀券id
        // 获取当前目标对象的事务代理对象
        proxy = (IVoucherOrderService) AopContext.currentProxy();
        // 把订单信息保存到阻塞队列
        orderTasks.add(voucherOrder);
        // 返回订单id
        return Result.ok(orderId);
    }

    /**
     * 将创建的秒杀券订单异步写入数据库
     *
     * @param voucherOrder 订单信息
     */
    @Override
    @Transactional
    public void createSecKillVoucherOrder(VoucherOrder voucherOrder) {
        // 根据用户id和优惠券id查询订单是否存在
        int count = query().eq("user_id", voucherOrder.getUserId()).eq("voucher_id", voucherOrder.getVoucherId()).count();
        // 一人一单判断
        if (count > 0) {
            // 该用户已经购买过了，不允许下多单
            log.error("该秒杀券用户已经购买过一次了！");
            return;
        }
        // 扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")    // set stoke = stoke - 1
                // where id = ? and stock > 0
                .eq("voucher_id", voucherOrder.getVoucherId())
                .gt("stock", 0)
                //.eq("stock", seckillVoucher.getStock())   // CAS乐观锁（成功卖出概率太低、需要用 stock > 0 来判断）
                .update();
        if (!success) {
            // 扣减失败
            log.error("扣减失败，秒杀券扣减失败（库存不足）！");
            return;
        }
        // 将订单信息写入数据库
        success = this.save(voucherOrder);
        if (!success) {
            // 创建秒杀券订单失败
            throw new RuntimeException("创建秒杀券订单失败！");
        }
    }
}
