package cn.icofun.common.governance.limit

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.listener.CkDataBus
import org.redisson.api.RateType
import org.redisson.api.RedissonClient
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

@Component
class CkTenantRateLimiter(
    private val redisson: RedissonClient,
    private val objectMapper: ObjectMapper,
    dataBus: CkDataBus
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 本地缓存限流配置 (L1)
    private val limitConfigExists = ConcurrentHashMap.newKeySet<String>()

    init {
        // 🔥 订阅 Nacos 限流配置变更
        dataBus.register<String>("ckai.governance.rate-limits") { id, configJson ->
            log.info("接收到动态限流配置更新: $id")
            updateLimits(configJson)
        }
    }

    private fun updateLimits(json: String) {
        if (json.isBlank()) return

        try {
            // 1. 解析新配置
            val newLimits: Map<String, Double> = objectMapper.readValue(
                json, object : TypeReference<Map<String, Double>>() {}
            )

            // 2. 清理旧配置并同步新速率到 Redis (预热)
            limitConfigExists.clear()

            newLimits.forEach { (key, qps) ->
                limitConfigExists.add(key)

                // 🔥 修正点 1: 使用 setRate 而不是 trySetRate
                // trySetRate 只有在 Key 不存在时才生效。更新配置必须用 setRate。
                // 🔥 修正点 2: 使用 java.time.Duration 替代废弃的 RateIntervalUnit
                val limiter = redisson.getRateLimiter("ckai:limit:$key")
                limiter.setRate(
                    RateType.OVERALL,
                    qps.toLong(),
                    Duration.ofSeconds(1) // 2026 标准 API
                )
            }
            log.info("限流规则已生效，共加载 ${newLimits.size} 条规则")
        } catch (e: Exception) {
            log.error("解析限流配置失败: ${e.message}", e)
        }
    }

    /**
     * 尝试获取令牌 (多租户物理隔离限流)
     */
    fun tryAcquire(path: String): Boolean {
        val tenantId = CkContext.getTenantId()

        // 匹配逻辑：先匹配具体的 tenant:path，没匹配到则匹配 default:path，再没匹配到则放行
        val hasConfig = limitConfigExists.contains("$tenantId:$path") ||
                limitConfigExists.contains("default:$path")

        if (!hasConfig) return true

        return try {
            // 这里我们使用具体的 tenantId 作为隔离 Key
            val limiter = redisson.getRateLimiter("ckai:limit:$tenantId:$path")
            limiter.tryAcquire()
        } catch (e: Exception) {
            log.error("🚨 Redis 限流器故障，已自动降级放行: ${e.message}")
            true // 降级策略：限流器坏了不能让业务挂掉
        }
    }
}