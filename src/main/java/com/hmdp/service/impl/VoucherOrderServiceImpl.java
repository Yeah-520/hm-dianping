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
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDateTime;

import static com.hmdp.utils.RedisConstants.SECKILL_VOUCHER_ORDER;

/**
 * <p>
 * 服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {
    @Resource
    private RedissonClient redissonClient;

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private RedisIdWorker redisIdWorker;

    @Override
    public Result seckillVoucher(Long voucherId) {
        SeckillVoucher voucher = seckillVoucherService.getById(voucherId);
        // 秒杀券不存在时直接返回友好提示，避免 NPE
        if (voucher == null) {
            return Result.fail("秒杀券不存在！");
        }

        if (voucher.getBeginTime().isAfter(LocalDateTime.now())) {
            return Result.fail("秒杀尚未开始！");
        }

        if (voucher.getEndTime().isBefore(LocalDateTime.now())) {
            return Result.fail("秒杀已经结束！");
        }

        if (voucher.getStock() <= 0) {
            return Result.fail("库存不足！");
        }

        // 判断是否是一人一单，如果是再去下订单
        Long userId = UserHolder.getUser().getId();
        // 尝试获取锁，参数分别是：获取锁的最大等待时间(期间会重试)，锁自动释放时间，时间单位
        // 空参表示默认参数，获取锁的最大等待时间waitTime为-1，表示获取失败不等待不重试，直接返回结果；锁自动释放时间leaseTime为30秒，表示超过30秒还没有释放的话会自动释放锁
        RLock lock = redissonClient.getLock(SECKILL_VOUCHER_ORDER + userId);
        boolean isLock = lock.tryLock();
        // 获取锁失败
        if (!isLock) {
            // 获取锁失败，返回错误信息或重试
            return Result.fail("不允许重复下单，一个人只允许下一单");
        }

        try {
            // 使用AopContext.currentProxy()方法拿到当前目标对象的代理对象
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            // 使用带有事务功能的代理对象去调用
            return proxy.createSecKillVoucherOrder(userId, voucherId);
        } finally {
            // 释放锁
            lock.unlock();
        }
    }

    /**
     * 判断是否是一人一单，如果是再去创建秒杀券订单
     *
     * @param userId    用户id
     * @param voucherId 订单id
     * @return 订单id
     */
    @Override
    @Transactional
    public Result createSecKillVoucherOrder(Long userId, Long voucherId) {
        // 根据用户id和优惠券id查询订单是否存在
        int count = query().eq("user_id", userId).eq("voucher_id", voucherId).count();
        if (count > 0) {
            // 该用户已经购买过了，不允许下多单
            return Result.fail("该秒杀券用户已经购买过一次了！");
        }
        // 扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")    // set stoke = stoke - 1
                .eq("voucher_id", voucherId).gt("stock", 0)    // where id = ? and stock > 0
                .update();
        if (!success) {
            // 扣减失败
            throw new RuntimeException("扣减失败，秒杀券扣减失败（库存不足）！");
        }
        // 创建订单
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(redisIdWorker.nextId(SECKILL_VOUCHER_ORDER));  // 订单id
        voucherOrder.setUserId(userId);   // 用户id
        voucherOrder.setVoucherId(voucherId);   // 代金券id
        success = this.save(voucherOrder);
        if (!success) {
            // 创建秒杀券订单失败
            throw new RuntimeException("创建秒杀券订单失败！");
        }
        // 返回订单id
        return Result.ok(voucherOrder.getId());
    }
}
