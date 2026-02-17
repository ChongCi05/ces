package cn.icofun.ckai.gateway.runtime.transform

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import cn.icofun.ckai.common.utils.CkDispatchers
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import com.github.benmanes.caffeine.cache.Cache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.reactor.mono
import org.reactivestreams.Publisher
import org.slf4j.LoggerFactory
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.data.redis.core.ReactiveRedisTemplate
import org.springframework.http.MediaType
import org.springframework.http.server.reactive.ServerHttpResponseDecorator
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import java.io.ByteArrayOutputStream
import java.time.Duration

/**
 * 响应集成变换插件 (The "Everything" Plugin)
 * 职责：在一个装饰器内完成 投影 + 脱敏 + I18n + DLP
 */
@Component
class ResponseIntegratedTransformPlugin(
    private val configProvider: GatewayConfigProvider,
    private val shaperEngine: ResponseShaperEngine,
    private val responseL1Cache: Cache<String, String>,
    private val redisTemplate: ReactiveRedisTemplate<String, String>
) : GatewayPlugin {

    private val log = LoggerFactory.getLogger(this::class.java)
    private val sideEffectScope = CoroutineScope(SupervisorJob() + CkDispatchers.Virtual)

    override fun getName() = "IntegratedTransformPlugin"
    override fun getOrder() = -50
    override fun isCritical() = false

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val request = exchange.request
        val cacheKey = exchange.getAttribute<String>(GatewayConstants.Redis.Key.RESPONSE_CACHE)

        val tid = CkContext.getTenantId()
        val sid = CkContext.getTraceId()

        val maskRules = configProvider.getMaskRules()
        val dlpRules = configProvider.getDlpRules().map { it.regex }.toList()
        val allowedProjection = configProvider.getProjectionFields().toSet()

        val fieldsParam = request.queryParams.getFirst(GatewayConstants.Http.Param.PROJECTION_FIELDS)
        val finalAllowedFields = if (fieldsParam.isNullOrBlank()) emptySet() else {
            val requested = fieldsParam.split(GatewayConstants.Basic.COMMA).map { it.trim() }.toSet()
            if (allowedProjection.isEmpty()) requested else requested.intersect(allowedProjection)
        }

        val decoratedResponse = object : ServerHttpResponseDecorator(exchange.response) {
            override fun writeWith(body: Publisher<out DataBuffer>): Mono<Void> {
                val contentType = delegate.headers.contentType
                if (contentType?.includes(MediaType.APPLICATION_JSON) != true) {
                    return super.writeWith(body)
                }

                return delegate.writeWith(
                    DataBufferUtils.join(body).flatMap { dataBuffer ->
                        val content = ByteArray(dataBuffer.readableByteCount())
                        dataBuffer.read(content)
                        DataBufferUtils.release(dataBuffer)

                        // 超过最大处理尺寸则跳过变换
                        if (content.size > GatewayConstants.Governance.Security.MAX_TRANSFORM_SIZE) {
                            return@flatMap Mono.just(delegate.bufferFactory().wrap(content))
                        }

                        mono(CkContext.asCoroutineElement(tid, sid)) {
                            try {
                                val out = ByteArrayOutputStream()
                                // 🚀 调用 common 模块的引擎执行重塑
                                shaperEngine.reshape(content, out, maskRules, finalAllowedFields, dlpRules)
                                val processedBytes = out.toByteArray()

                                // 🚀 异步处理副作用：自动回填 L1 和 L2 缓存
                                handleSideEffects(cacheKey, processedBytes, exchange)

                                delegate.bufferFactory().wrap(processedBytes)
                            } catch (ex: Exception) {
                                log.error("❌ [Transform] Processing failed for path {}: {}", request.path, ex.message)
                                delegate.bufferFactory().wrap(content)
                            }
                        }
                    }
                )
            }
        }

        val mutatedExchange = exchange.mutate().response(decoratedResponse).build()
        chain.execute(mutatedExchange)

    }


    /**
     * 处理副作用（缓存写入、审计记录），必须异步以防阻塞写性能
     */
    private fun handleSideEffects(cacheKey: String?, bytes: ByteArray, exchange: ServerWebExchange) {
        if (cacheKey.isNullOrBlank()) return

        val processedStr = String(bytes, Charsets.UTF_8)

        exchange.attributes[GatewayConstants.Http.Context.MASKED_RESPONSE_ATTR] = processedStr

        val ttlSeconds = exchange.getAttribute<Long>(GatewayConstants.Redis.Key.CACHE_TTL) ?: 600L


        sideEffectScope.launch {
            try {
                responseL1Cache.put(cacheKey, processedStr)

                redisTemplate.opsForValue()
                    .set(cacheKey, processedStr, Duration.ofMinutes(ttlSeconds))
                    .awaitSingle()
                log.debug("✅ [Cache] Backfilled L1/L2 for key: {}", cacheKey)
            } catch (e: Exception) {
                log.error("❌ [Cache] Backfill failed for key {}: {}", cacheKey, e.message)

            }
        }
    }
}