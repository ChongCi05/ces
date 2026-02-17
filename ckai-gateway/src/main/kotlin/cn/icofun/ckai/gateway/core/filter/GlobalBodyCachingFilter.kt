package cn.icofun.ckai.gateway.core.filter

import cn.icofun.ckai.api.model.constants.GatewayConstants
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.http.server.reactive.ServerHttpRequestDecorator
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.nio.charset.StandardCharsets

@Component
class GlobalBodyCachingFilter : WebFilter, Ordered {

    private val logger = LoggerFactory.getLogger(this::class.java)

    private val MAX_CACHE_BYTES = 256 * 1024L

    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE

    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        if (shouldSkipCaching(exchange)) {
            return chain.filter(exchange)
        }

        return DataBufferUtils.join(exchange.request.body)
            .flatMap { joinedBuffer ->

                val length = joinedBuffer.readableByteCount()
                val bytes = ByteArray(length)

                joinedBuffer.read(bytes)
                DataBufferUtils.release(joinedBuffer)

                if (length > 0 && length > MAX_CACHE_BYTES) {
                    try {
                        val bodyString = String(bytes, StandardCharsets.UTF_8)
                        // 存入 Attribute，供后续插件 (WAF, Sign, Log) 使用
                        exchange.attributes[GatewayConstants.Http.Context.CACHE_REQUEST_BODY] = bodyString
                    } catch (e: Exception) {
                        logger.warn("Failed to cache body string", e)
                    }
                    logger.warn("Body too large to cache: {} bytes. Skip caching.", length)
                } else if (length > MAX_CACHE_BYTES) {
                    logger.warn("Request body too large ({} bytes), skipping cache.", length)
                }

                val mutatedRequest = object : ServerHttpRequestDecorator(exchange.request) {
                    override fun getBody() = Flux.just(exchange.response.bufferFactory().wrap(bytes))
                }

                chain.filter(exchange.mutate().request(mutatedRequest).build())

            }
            .switchIfEmpty(chain.filter(exchange))
    }

    private fun shouldSkipCaching(exchange: ServerWebExchange): Boolean {
        val method = exchange.request.method
        if (method == HttpMethod.GET || method == HttpMethod.DELETE || method == HttpMethod.HEAD) return true
        val contentType = exchange.request.headers.contentType
        val isJsonOrText = contentType?.let {
            it.includes(MediaType.APPLICATION_JSON) || it.includes(MediaType.TEXT_PLAIN)
        } ?: false
        if (!isJsonOrText) return false

        val contentLength = exchange.request.headers.contentLength
        return contentLength > MAX_CACHE_BYTES
    }
}