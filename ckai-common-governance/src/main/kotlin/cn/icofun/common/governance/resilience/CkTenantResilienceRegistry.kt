package cn.icofun.common.governance.resilience

import cn.icofun.common.governance.config.CkResilienceProperties
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Component
class CkTenantResilienceRegistry(val properties: CkResilienceProperties) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 存储租户失败计数：Key = "tenantId:method"
    private val failureCounters: Cache<String, AtomicInteger> = Caffeine.newBuilder()
        .expireAfterWrite(1, TimeUnit.HOURS)
        .build()

    // 存储处于熔断状态的租户：Key = "tenantId:method", Value = 熔断结束时间
    private val brokenTenants: Cache<String, Long> = Caffeine.newBuilder()
        .expireAfterWrite(1, TimeUnit.DAYS)
        .build()

    fun isBroken(tenantId: String, methodKey: String): Boolean {
        val key = "$tenantId:$methodKey"
        val openUntil = brokenTenants.getIfPresent(key) ?: return false

        // 检查熔断是否到期
        if (System.currentTimeMillis() > openUntil) {
            brokenTenants.invalidate(key)
            return false
        }
        return true
    }

    fun recordFailure(tenantId: String, methodKey: String) {
        val key = "$tenantId:$methodKey"
        val count = failureCounters.get(key) { AtomicInteger(0) }.incrementAndGet()

        if (count >= properties.failureThreshold) {
            val openUntil = System.currentTimeMillis() + properties.waitDurationInOpenState
            brokenTenants.put(key, openUntil)
            failureCounters.invalidate(key) // 开启熔断后清空计数器
            log.error("🚨 [Resilience] 租户熔断激活! Tenant: $tenantId, Method: $methodKey, 预计恢复时间: $openUntil")
        }
    }

    fun recordSuccess(tenantId: String, methodKey: String) {
        failureCounters.invalidate("$tenantId:$methodKey")
    }
}