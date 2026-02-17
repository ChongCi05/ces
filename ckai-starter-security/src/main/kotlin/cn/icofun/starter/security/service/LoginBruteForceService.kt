package cn.icofun.starter.security.service

import cn.icofun.common.core.exception.BusinessException
import cn.icofun.common.core.exception.GlobalErrorCode
import org.redisson.api.RedissonClient
import org.springframework.stereotype.Service
import java.time.Duration

@Service
class LoginBruteForceService(private val redisson: RedissonClient) {

    private val FAIL_COUNT_KEY = "ckai:login:fail:"
    private val LOCK_FLAG_KEY = "ckai:login:lock:"
    private val MAX_ATTEMPTS = 5         // 最大失败次数
    private val LOCK_MINUTES = 15L      // 锁定时间（分钟）

    /**
     * 1. 登录前检查：如果被锁定，直接抛出异常
     */
    fun validate(username: String) {
        val lockKey = "$LOCK_FLAG_KEY$username"
        val isLocked = redisson.getBucket<Boolean>(lockKey).get() ?: false
        if (isLocked) {
            throw BusinessException(GlobalErrorCode.LOGIN_LOCKED)
        }
    }

    /**
     * 2. 登录失败处理：增加计数，达到阈值则锁定
     */
    fun recordFailure(username: String) {
        val failKey = "$FAIL_COUNT_KEY$username"
        val counter = redisson.getAtomicLong(failKey)
        val currentFails = counter.incrementAndGet()

        // 第一次失败时设置计数器的有效期（如1小时），防止陈旧数据永远存在
        if (currentFails == 1L) {
            counter.expire(Duration.ofHours(1))
        }

        if (currentFails >= MAX_ATTEMPTS) {
            // 🌟 触发锁定：设置锁定标记，过期时间为 15 分钟
            redisson.getBucket<Boolean>("$LOCK_FLAG_KEY$username")
                .set(true, Duration.ofMinutes(LOCK_MINUTES))
            // 锁定后清除失败计数
            counter.delete()
        }
    }

    /**
     * 3. 登录成功处理：重置所有关联状态
     */
    fun reset(username: String) {
        redisson.getAtomicLong("$FAIL_COUNT_KEY$username").delete()
        redisson.getBucket<Boolean>("$LOCK_FLAG_KEY$username").delete()
    }
}