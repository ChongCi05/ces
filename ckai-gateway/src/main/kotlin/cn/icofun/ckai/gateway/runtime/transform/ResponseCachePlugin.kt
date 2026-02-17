package cn.icofun.ckai.gateway.runtime.transform

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.utils.Sha256Utils
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import com.github.benmanes.caffeine.cache.Cache
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.data.redis.core.ReactiveRedisTemplate
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono

/**
 * 响应缓存插件
 * 100% 对齐重构版常量池，实现 GET 请求的 Redis 级响应复用
 */
@Component
class ResponseCachePlugin(
    private val responseL1Cache: Cache<String, String>,
    private val redisTemplate: ReactiveRedisTemplate<String, String>
) : GatewayPlugin {

    private val log = LoggerFactory.getLogger(this::class.java)

    override fun getName() = "ResponseCachePlugin"
    override fun getOrder() = -800
    override fun isCritical() = false

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val request = exchange.request

        if (request.method != HttpMethod.GET) return chain.execute(exchange)

        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)

        val metadata = route?.metadata
        val enabled = route?.metadata?.get(GatewayConstants.Core.Metadata.CACHE_ENABLED)
            ?.toString()?.toBoolean() ?: false
        if (!enabled) return chain.execute(exchange)

        val ttlSeconds = metadata?.get(GatewayConstants.Core.Metadata.CACHE_TTL)?.toString()?.toLong() ?: 600L
        val cacheKey = buildCacheKey(route.id, exchange)

        responseL1Cache.getIfPresent(cacheKey)?.let {
            log.debug("⚡ [Cache] L1 Hit: {}", cacheKey)
            return writeHitResponse(exchange, it, "L1_HIT")
        }

        try {
            val redisHit = redisTemplate.opsForValue().get(cacheKey).awaitSingleOrNull()
            if (redisHit != null) {
                log.debug("📡 [Cache] L2 Hit: {}", cacheKey)
                // 回填 L1 提升下次性能
                responseL1Cache.put(cacheKey, redisHit)
                return writeHitResponse(exchange, redisHit, "L2_HIT")
            }
        } catch (e: Exception) {
            log.error("❌ [Cache] Redis access error: {}", e.message)
        }

        exchange.attributes[GatewayConstants.Redis.Key.RESPONSE_CACHE] = cacheKey
        exchange.attributes[GatewayConstants.Redis.Key.CACHE_TTL] = ttlSeconds
        chain.execute(exchange)
    }

    /**
     * 🚀 新增：缓存主动失效（Eviction）入口
     * 当你调用这个方法，它会清理本地，并可以扩展发送 Redis 消息通知其他节点
     */
    suspend fun evict(routeId: String, path: String, queryParams: Map<String, String>) {
        // 构建 Key 并清理
        val key = buildCacheKeyInternal(routeId, path, queryParams)
        responseL1Cache.invalidate(key)
        redisTemplate.delete(key).awaitSingleOrNull()

        // 广播失效事件 (Pub/Sub)
        redisTemplate.convertAndSend(GatewayConstants.Redis.Channel.CACHE_EVICT, key).awaitSingleOrNull()
        log.info("♻️ [Cache] Evicted and Broadcasted: {}", key)
    }

    private fun buildCacheKey(routeId: String, exchange: ServerWebExchange): String {
        val request = exchange.request
        val path = request.path.value()

        val query = request.queryParams.toSingleValueMap()
            .toSortedMap()
            .entries
            .joinToString(separator = "&") { "${it.key}=${it.value}" }

        val rawKey = "$path?$query"
        return "cache:$routeId:${Sha256Utils.sha256AsHex(rawKey.toByteArray())}"
    }

    private fun buildCacheKeyInternal(routeId: String, path: String, params: Map<String, String>): String {
        val query = params.toSortedMap()
            .entries
            .joinToString(separator = "&") { "${it.key}=${it.value}" }
        val rawKey = "$path?$query"
        return "cache:$routeId:${Sha256Utils.sha256AsHex(rawKey.toByteArray())}"
    }

    private suspend fun writeHitResponse(exchange: ServerWebExchange, json: String, status: String) {
        val response = exchange.response
        response.headers.contentType = MediaType.APPLICATION_JSON
        response.headers.set(GatewayConstants.Http.Header.X_CACHE_STATUS, status)
        response.headers.set(GatewayConstants.Http.Header.TRACE_ID, CkContext.getTraceId())

        val bytes = json.toByteArray()
        val buffer = response.bufferFactory().wrap(bytes)
        response.writeWith(Mono.just(buffer)).awaitSingleOrNull()
    }


}