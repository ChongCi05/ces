package cn.icofun.ckai.gateway.runtime.traffic.control

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.api.model.dto.monitor.LimitAuditDetail
import cn.icofun.ckai.api.model.dto.response.StandardApiResponse
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import cn.icofun.ckai.common.monitor.MonitorProvider
import cn.icofun.ckai.common.utils.IpUtils
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import tools.jackson.databind.ObjectMapper
import java.time.Duration

@Component
class UnifiedTrafficControlPlugin(
    private val rateLimiterRegistry: RateLimiterRegistry,
    private val redisTemplate: ReactiveStringRedisTemplate,
    private val gatewayConfigService: GatewayConfigProvider,
    private val objectMapper: ObjectMapper,
    private val monitorService: MonitorProvider,
    private val throttlingSystem: AdaptiveThrottlingSystem,
) : GatewayPlugin {

    private val log = LoggerFactory.getLogger(this::class.java)

    private val slidingScript = DefaultRedisScript<List<*>>().apply {
        setScriptText(
            """
            -- KEYS[1]: 限流 Key (例如 ratelimit:sliding:tenant1:path:ip)
            -- ARGV[1]: 当前毫秒时间戳 (System.currentTimeMillis())
            -- ARGV[2]: 窗口长度（毫秒，例如 60000 代表 1 分钟）
            -- ARGV[3]: 限制请求数 (Threshold)
            
            local window_start = tonumber(ARGV[1]) - tonumber(ARGV[2])
            local current_time = tonumber(ARGV[1])
            local limit = tonumber(ARGV[3])
            
            -- 1. 移除窗口时间之外的旧数据
            redis.call('zremrangebyscore', KEYS[1], '-inf', window_start)
            
            -- 2. 统计当前窗口内的请求总数
            local current_count = redis.call('zcard', KEYS[1])
            
            if current_count >= limit then
                -- 3a. 超限，返回失败
                -- 返回：[allowed, remaining, retry_after_ms]
                -- 计算大概多久后窗口会腾出位置（取最早一个元素的过期时间）
                local oldest = redis.call('zrange', KEYS[1], 0, 0, 'withscores')
                local retry_after = 0
                if oldest[2] then
                    retry_after = tonumber(oldest[2]) + tonumber(ARGV[2]) - current_time
                end
                return {0, 0, retry_after}
            else
                -- 3b. 未超限，记录本次请求
                -- 使用时间戳+随机数防止在高并发下同一毫秒的成员冲突
                redis.call('zadd', KEYS[1], current_time, current_time .. math.random())
                -- 设置 Key 的过期时间（窗口长度 + 缓冲）
                redis.call('pexpire', KEYS[1], tonumber(ARGV[2]) + 1000)
                
                local remaining = limit - current_count - 1
                return {1, remaining, 0}
            end
        """
        )
        resultType = List::class.java
    }

    override fun getName() = "UnifiedTrafficControlPlugin"
    override fun getOrder() = -100

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val routeId = route?.id ?: GatewayConstants.Basic.UNKNOWN
        val metadata = route?.metadata ?: emptyMap()

        if (isL1Enabled(metadata)) {
            val rawL1Limit = getL1Limit(metadata)
            val adaptiveL1Limit = throttlingSystem.getAdjustedLimit(rawL1Limit)

            val l1Limiter = rateLimiterRegistry.rateLimiter(routeId) {
                RateLimiterConfig.custom()
                    .limitRefreshPeriod(Duration.ofSeconds(60))
                    .limitForPeriod(adaptiveL1Limit).build()
            }
            if (!l1Limiter.acquirePermission()) {
                return handleLimitExceeded(exchange, 5L, "L1_LOCAL_ADAPTIVE")
            }
        }


        val tenantId = CkContext.getTenantId()
        val ip = IpUtils.getClientIp(exchange)
        val path = exchange.request.path.value()

        val rawL2Limit = gatewayConfigService.getLimitThreshold("WINDOW", tenantId)
        val adaptiveL2Limit = throttlingSystem.getAdjustedLimit(rawL2Limit)

        val windowMs = 60000L
        val limit = gatewayConfigService.getLimitThreshold("WINDOW", tenantId).toLong()

        val redisKey = "ratelimit:sliding:$tenantId:$path:$ip"

        val result = try {
            val now = System.currentTimeMillis()

            redisTemplate.execute(
                slidingScript,
                listOf(redisKey),
                listOf(
                    now.toString(), // ARGV[1]
                    windowMs.toString(),                  // ARGV[2]
                    adaptiveL2Limit.toString()                      // ARGV[3]
                )
            ).awaitSingle() as List<*>
        } catch (e: Exception) {
            log.error("❌ Sliding Window Error: {}", e.message)
            return chain.execute(exchange)
        }

        val allowed = (result[0] as Number).toInt() == 1
        val remaining = (result[1] as Number).toLong()
        val retryAfterMs = (result[2] as Number).toLong()

        exchange.response.headers.apply {
            set("X-RateLimit-Remaining", remaining.toString())
            if (!allowed) set("Retry-After", (retryAfterMs / 1000).toString())
        }

        if (allowed) {
            chain.execute(exchange)
        } else {
            triggerLimitAudit(tenantId, ip, path, limit.toInt())
            handleLimitExceeded(exchange, retryAfterMs / 1000, "SLIDING_L2")
        }
    }

    private fun isL1Enabled(metadata: Map<String, Any>) =
        metadata["rate_limit_enabled"]?.toString()?.toBoolean() ?: false

    private fun getL1Limit(metadata: Map<String, Any>) = metadata["rate_limit_count"]?.toString()?.toIntOrNull()
        ?: GatewayConstants.Governance.RateLimit.DEFAULT_LIMIT

    private suspend fun triggerLimitAudit(appId: String, ip: String, path: String, threshold: Int) {
        val detail = LimitAuditDetail(appId, ip, path, threshold, "FINE_GRAINED")

        monitorService.recordSystemAudit(
            configId = appId,
            configType = "LIMIT_RULE",
            action = "Throttled",
            details = detail
        )
    }

    private suspend fun handleLimitExceeded(exchange: ServerWebExchange, retryAfter: Long, type: String) {
        log.warn("⚠️ [$type Limit] Triggered for Trace: {}", CkContext.getTraceId())
        val response = exchange.response
        response.statusCode = HttpStatus.TOO_MANY_REQUESTS
        response.headers.contentType = MediaType.APPLICATION_JSON
        response.headers.set("Retry-After", retryAfter.toString())

        val apiResponse = StandardApiResponse.fail<Any>(429, "Too Many Requests").apply {
            this.traceId = CkContext.getTraceId()
        }
        val bytes = objectMapper.writeValueAsBytes(apiResponse)
        response.writeWith(Mono.just(response.bufferFactory().wrap(bytes))).awaitSingleOrNull()
    }
}