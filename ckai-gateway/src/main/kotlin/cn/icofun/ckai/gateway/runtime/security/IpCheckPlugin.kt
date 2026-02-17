package cn.icofun.ckai.gateway.runtime.security

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.exception.BusinessException
import cn.icofun.ckai.api.exception.GlobalErrorCode
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import cn.icofun.ckai.common.utils.CkExpressionEvaluator
import cn.icofun.ckai.common.utils.IpUtils
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.delay
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange

/**
 * IP 准入校验插件
 * 负责：
 * 1. 识别内部回环 IP 并放行
 * 2. 校验 Redis 动态黑名单
 */
@Component
class IpCheckPlugin(
    private val configService: GatewayConfigProvider,
    private val ruleExecutor: CkExpressionEvaluator,
    private val redisTemplate: ReactiveStringRedisTemplate
) : GatewayPlugin {
    private val log = LoggerFactory.getLogger(this::class.java)

    private val IP_INTERNAL = setOf("127.0.0.1", "0:0:0:0:0:0:0:1")

    private companion object {
        const val RISK_KEY_PREFIX = "ckai:sec:risk:"
        const val BAN_KEY_PREFIX = "ckai:sec:ban:"
        const val HIGH_RISK_THRESHOLD = 50
        const val BAN_THRESHOLD = 100
    }

    private val LUA_CHECK_SCRIPT = RedisScript.of(
        """
        local banKey = KEYS[1]
        local riskKey = KEYS[2]
        local isBanned = redis.call('EXISTS', banKey)
        local riskScore = redis.call('GET', riskKey)
        if riskScore == false then riskScore = 0 end
        return {tonumber(isBanned), tonumber(riskScore)}
        """.trimIndent(), List::class.java
    )

    override fun getName(): String = "IpCheckPlugin"
    override fun getOrder(): Int = -2100
    override fun isCritical() = true

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val ip = IpUtils.getClientIp(exchange)

        log.debug("🌐 Access Check | IP: {}", ip)
        if (IP_INTERNAL.contains(ip)) return chain.execute(exchange)

        if (configService.isIpBlacklisted(ip)) {
            log.warn("🛑 [Security] IP Blocked by Blacklist: {}", ip)
            throw BusinessException(GlobalErrorCode.IP_DENIED, args = arrayOf(ip))
        }

        checkActiveDefenseStatus(ip)

        val ipRule = configService.getIpAccessRule()

        if (!ipRule.isNullOrBlank()) {
            val env = mutableMapOf<String, Any>(
                "ip" to ip,
                "tenantId" to CkContext.getTenantId(),
                "path" to exchange.request.uri.path
            )
            if (!ruleExecutor.judge(ipRule, env)) {
                log.warn("🛑 [Security] IP Blocked by Aviator Rule: {} | IP: {}", ipRule, ip)
                redisTemplate.opsForValue().increment("ckai:sec:risk:$ip", 5).subscribe()
                throw BusinessException(GlobalErrorCode.IP_DENIED, args = arrayOf(ip))
            }
        }
        chain.execute(exchange)
    }

    /**
     * ⚔️ 主动防御核心逻辑
     */
    private suspend fun checkActiveDefenseStatus(ip: String) {
        val banKey = "$BAN_KEY_PREFIX$ip"
        val riskKey = "$RISK_KEY_PREFIX$ip"

        val result = redisTemplate.execute(
            LUA_CHECK_SCRIPT,
            listOf(banKey, riskKey),
            emptyList<String>()
        ).next().awaitSingleOrNull() ?: return

        val isBannedVal = (result[0] as? Number)?.toLong() ?: 0L
        val riskScoreVal = (result[1] as? Number)?.toInt() ?: 0

        val isBanned = isBannedVal == 1L

        // 检查是否已被自动封禁
        if (isBanned) {
            log.warn("⛔ [Active-Defense] IP Auto-Banned: {}", ip)
            throw BusinessException(GlobalErrorCode.IP_DENIED, args = arrayOf(ip))
        }

        if (riskScoreVal > HIGH_RISK_THRESHOLD) {
            val delayMs = (500..2000).random().toLong()
            log.info("🐢 [Active-Defense] Tarpit Triggered for High Risk IP: {} | Delay: {}ms", ip, delayMs)
            delay(delayMs)
        }
    }
}