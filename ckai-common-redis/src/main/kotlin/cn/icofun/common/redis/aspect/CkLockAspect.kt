package cn.icofun.common.redis.aspect

import cn.icofun.common.core.annotation.CkLock
import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.exception.BusinessException
import cn.icofun.common.core.exception.GlobalErrorCode
import cn.icofun.common.core.exception.IErrorCode
import cn.icofun.common.core.utils.CkSpelUtils
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.redisson.api.RedissonClient
import org.springframework.stereotype.Component

@Aspect
@Component
class CkLockAspect(
    private val redissonClient: RedissonClient
) {
    @Around("@annotation(ckLock)")
    fun around(point: ProceedingJoinPoint, ckLock: CkLock): Any? {
        val rawKey = CkSpelUtils.parse(point, ckLock.key)
        rawKey?.let { if (it.isBlank()) throw BusinessException(GlobalErrorCode.BUSINESS_ERROR) }

        val tenantId = CkContext.getTenantId()
        val finalKey = "lock:$tenantId:$rawKey"

        val lock = redissonClient.getLock(finalKey)
        var isLocked = false

        try {
            isLocked = lock.tryLock(ckLock.waitTime, ckLock.leaseTime, ckLock.unit)

            if (isLocked) {
                return point.proceed()
            } else {
                throw BusinessException(GlobalErrorCode.LOCK_ACQUIRE_FAILED, "订单正在处理中，请勿重复点击")
            }
        } finally {
            if (isLocked && lock.isHeldByCurrentThread) {
                lock.unlock()
            }
        }
    }
}