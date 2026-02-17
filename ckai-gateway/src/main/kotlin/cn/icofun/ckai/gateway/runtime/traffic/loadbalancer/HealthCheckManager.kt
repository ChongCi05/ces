package cn.icofun.ckai.gateway.runtime.traffic.loadbalancer

import cn.icofun.ckai.api.model.constants.GatewayConstants
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.cloud.client.discovery.DiscoveryClient
import org.springframework.data.redis.core.ReactiveRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow
import kotlin.random.Random

/**
 * 本地健康状态管理器
 * 100% 对齐重构版常量池，实现基于本地 L1 缓存与 Redis 同步的实例隔离状态维护
 */
@Component
class HealthCheckManager(
    private val redisTemplate: ReactiveRedisTemplate<String, String>,
    private val discoveryClient: DiscoveryClient
) {
    private val log = LoggerFactory.getLogger(this::class.java)

    // 基础隔离参数
    private val BASE_ISOLATION_SEC = 30L     // 初始隔离 30s
    private val MAX_ISOLATION_SEC = 3600L    // 最大隔离 1小时
    private val FLAPPING_WINDOW_MS = 300000L // 闪退判定窗口：5分钟内再次故障视为频繁闪退

    private val PANIC_THRESHOLD = 0.2

    // 本地状态存储
    private val unhealthyInstances = ConcurrentHashMap<String, Long>() // instanceId -> 隔离截止时间戳
    private val failureCountMap = ConcurrentHashMap<String, Int>()    // instanceId -> 连续故障次数
    private val lastHealthyTimeMap = ConcurrentHashMap<String, Long>() // instanceId -> 上次恢复正常的时间戳

    suspend fun markUnhealthy(instanceId: String, serviceId: String? = null) {
        val now = System.currentTimeMillis()

        if (serviceId != null) {
            val allInstances = discoveryClient.getInstances(serviceId)
            val totalCount = allInstances.size

            // 计算当前本地已隔离的该服务实例数
            val isolatedCount = unhealthyInstances.keys.count { it.startsWith(serviceId) }
            val remainingCount = totalCount - isolatedCount - 1 // 模拟如果再隔离一个

            if (totalCount > 1 && (remainingCount.toDouble() / totalCount) < PANIC_THRESHOLD) {
                log.error("🔥 [Panic-Mode] $serviceId: Isolation refused! Remaining: $remainingCount/$totalCount. Preventing total blackout.")
                return // 直接返回，不进行隔离动作
            }
        }

        val lastHealthy = lastHealthyTimeMap.getOrDefault(instanceId, 0L)
        val isFlapping = (now - lastHealthy) < FLAPPING_WINDOW_MS

        val count = if (isFlapping) {
            failureCountMap.compute(instanceId) { _, v -> (v ?: 0) + 1 } ?: 1
        } else {
            failureCountMap[instanceId] = 1
            1
        }

        val isolationSec = minOf(
            BASE_ISOLATION_SEC * 2.0.pow(count - 1).toLong(),
            MAX_ISOLATION_SEC
        )

        val deadline = now + (isolationSec * 1000)
        unhealthyInstances[instanceId] = deadline

        log.warn(
            "🚨 [Health] Instance {} isolated for {}s (FailCount: {}, Flapping: {})",
            instanceId, isolationSec, count, isFlapping
        )

        val redisKey = GatewayConstants.Redis.key(GatewayConstants.Redis.Key.UNHEALTHY_INSTANCES, instanceId)

        try {
            redisTemplate.opsForValue()
                .set(redisKey, deadline.toString(), Duration.ofSeconds(isolationSec))
                .awaitSingle()
        } catch (e: Exception) {
            log.error("❌ [Health] Redis sync failed for {}: {}", instanceId, e.message)
        }
    }

    suspend fun markHealthy(instanceId: String) {
        val now = System.currentTimeMillis()

        if (unhealthyInstances.remove(instanceId) != null) {
            log.info("🌈 [Health] Instance {} recovered (Local View).", instanceId)

            lastHealthyTimeMap[instanceId] = now

            val redisKey = GatewayConstants.Redis.key(GatewayConstants.Redis.Key.UNHEALTHY_INSTANCES, instanceId)
            try {
                redisTemplate.delete(redisKey).awaitSingleOrNull()
            } catch (e: Exception) {
                log.error("❌ [Health] Redis delete failed for {}: {}", instanceId, e.message)
            }
        }
    }

    fun isHealthy(instanceId: String): Boolean {
        val now = System.currentTimeMillis()

        val deadline = unhealthyInstances[instanceId] ?: return true
        if (now > deadline) {
            unhealthyInstances.remove(instanceId)
            lastHealthyTimeMap[instanceId] = now
        }else{
            return false
        }

        // 2. 🚀 平滑回归 (Warm-up) 逻辑
        val recoveryTime = lastHealthyTimeMap[instanceId] ?: return true
        val elapsed = now - recoveryTime

        val weight = when {
            elapsed < 30_000 -> 10   // 0-30s: 只分 10% 流量
            elapsed < 60_000 -> 50   // 30-60s: 分 50% 流量
            else -> {
                // 超过 1 分钟，认为完全恢复，移除标记以提升性能
                lastHealthyTimeMap.remove(instanceId)
                100
            }
        }

        if (weight == 100) return true

        // 3. 概率过滤：利用随机数决定本次请求是否命中该实例
        val luckyStrike = Random.nextInt(100) < weight

        if (!luckyStrike) {
            // 没抽中，逻辑上认为它“暂不可用”，让负载均衡器去找下一个实例
            log.debug("🛡️ [Warm-up] Throttling instance {}. Weight: {}%", instanceId, weight)
        }

        return luckyStrike
    }

    fun getUnhealthyMap(): Map<String, Long> = unhealthyInstances.toMap()

    suspend fun syncFromGlobal() {
        val pattern = GatewayConstants.Redis.key(GatewayConstants.Redis.Key.UNHEALTHY_INSTANCES, "*")
        try {
            val keys = redisTemplate.keys(pattern).collectList().awaitSingle()
            val now = System.currentTimeMillis()

            keys.forEach { key ->
                val instanceId = key.split(":").last()
                val deadlineStr = redisTemplate.opsForValue().get(key).awaitSingleOrNull()
                val deadline = deadlineStr?.toLong() ?: (now + 30000)

                if (deadline > now) {
                    unhealthyInstances[instanceId] = deadline
                }
            }

            unhealthyInstances.keys.removeIf { isHealthy(it) }
        } catch (e: Exception) {
            log.error("❌ [Health] Global sync failed: {}", e.message)
        }
    }
}