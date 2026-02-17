package cn.icofun.ckai.gateway.runtime.security

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.exception.BusinessException
import cn.icofun.ckai.api.exception.GlobalErrorCode
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import cn.icofun.ckai.common.utils.CkExpressionEvaluator
import cn.icofun.ckai.common.utils.IpUtils
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.*
import kotlin.math.abs

/**
 * 开放平台签名校验插件 (重构版)
 * 职责：防篡改 (Sign)、防重放 (Nonce)、防过期 (Timestamp)
 */
@Component
class SignaturePlugin(
    private val gatewayConfigProvider: GatewayConfigProvider,
    private val ruleExecutor: CkExpressionEvaluator,
    private val redisTemplate: ReactiveStringRedisTemplate
) : GatewayPlugin {
    private val log = LoggerFactory.getLogger(this::class.java)

    private companion object {
        const val TIMEOUT_MS = 300_000L // 5分钟
        const val SIGN_SCHEME = "SHA-256"
        const val NONCE_KEY_PREFIX = "ckai:gateway:nonce:"
    }

    private val digestThreadLocal = ThreadLocal.withInitial { MessageDigest.getInstance(SIGN_SCHEME) }

    override fun getName(): String = "SignaturePlugin"
    override fun getOrder(): Int = -1800
    override fun isCritical() = true

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val request = exchange.request
        val path = request.path.value()
        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val metadata = route?.metadata ?: emptyMap()

        val skipRule = gatewayConfigProvider.getSignSkipRule()
        val shouldSkip = if (!skipRule.isNullOrBlank()) {
            ruleExecutor.judge(
                skipRule, mapOf(
                    "path" to path,
                    "metadata" to metadata,
                    "headers" to request.headers.toSingleValueMap()
                )
            )
        } else {
            // 默认逻辑: 如果 metadata 没开就不验
            metadata["sign_enabled"] != "true"
        }

        if (shouldSkip) return chain.execute(exchange)


        val headers = request.headers
        val appInfo = headers.getFirst(GatewayConstants.Http.Header.APP_INFO) ?: ""
        val sign = headers.getFirst(GatewayConstants.Http.Header.SIGN) ?: ""
        val timestampStr = headers.getFirst(GatewayConstants.Http.Header.TIMESTAMP) ?: "0"
        val nonce = headers.getFirst(GatewayConstants.Http.Header.NONCE) ?: ""


        if (appInfo.isBlank() || sign.isBlank() || nonce.isBlank()) {
            throw BusinessException(GlobalErrorCode.SIGN_PARAM_MISSING)
        }

        val timestamp = timestampStr.toLongOrNull() ?: 0L
        if (abs(System.currentTimeMillis() - timestamp) > TIMEOUT_MS) {
            throw BusinessException(GlobalErrorCode.SIGN_EXPIRED)
        }

        val nonceKey = "$NONCE_KEY_PREFIX$appInfo:$nonce"
        val isFirstUse = redisTemplate.opsForValue()
            .setIfAbsent(nonceKey, "1", Duration.ofMillis(TIMEOUT_MS + 10000L))
            .awaitSingle() ?: false

        if (!isFirstUse) {
            val ip = IpUtils.getClientIp(exchange)
            log.warn("🛑 [Sign] Replay Attack Detected! | Nonce: {} | Trace: {}", nonce, CkContext.getTraceId())
            redisTemplate.opsForValue().set("ckai:sec:ban:$ip", "replay_attack", Duration.ofHours(1))
                .awaitSingleOrNull()
            throw BusinessException(GlobalErrorCode.SIGN_NONCE_USED)
        }

        val appId = appInfo.split(".").lastOrNull() ?: ""
        val appSecret = gatewayConfigProvider.getAppSecret(appId)

        if (appSecret.isBlank()) {
            throw BusinessException(GlobalErrorCode.SIGN_CHECK_FAILED)
        }

        val isValid = withContext(Dispatchers.Default) {
            val calculatedSign = calculateSignature(exchange, appInfo, timestampStr, nonce, appSecret)
            calculatedSign.equals(sign, ignoreCase = true)
        }

        if (!isValid) {
            val ip = IpUtils.getClientIp(exchange)
            log.warn("🛑 [Sign] Verification Failed | AppId: {} | Trace: {}", appId, CkContext.getTraceId())
            redisTemplate.opsForValue().increment("ckai:sec:risk:$ip", 10).awaitSingleOrNull()
            throw BusinessException(GlobalErrorCode.SIGN_CHECK_FAILED)
        }

        chain.execute(exchange)
    }

    private fun calculateSignature(
        exchange: ServerWebExchange,
        appInfo: String,
        timestamp: String,
        nonce: String,
        secret: String
    ): String {
        val request = exchange.request
        val cachedBody = exchange.getAttribute<String>(GatewayConstants.Http.Context.CACHE_REQUEST_BODY) ?: ""

        val digest = digestThreadLocal.get()
        digest.reset()

        val eq = "=".toByteArray()
        val and = "&".toByteArray()

        update(digest, "app_info", appInfo, eq, and)
        update(digest, "nonce", nonce, eq, and)
        update(digest, "timestamp", timestamp, eq, and)

        TreeMap(request.queryParams).forEach { (key, value) ->
            if (value.isNotEmpty()) update(digest, key, value[0], eq, and)
        }

        digest.update("secret".toByteArray())
        digest.update(eq)
        digest.update(secret.toByteArray())

        if (cachedBody.isNotBlank()) {
            digest.update(and)
            digest.update("body".toByteArray())
            digest.update(eq)
            digest.update(cachedBody.toByteArray(StandardCharsets.UTF_8))
        }

        return HexFormat.of().formatHex(digest.digest())
    }

    private fun update(digest: MessageDigest, key: String, value: String, eq: ByteArray, and: ByteArray) {
        digest.update(key.toByteArray())
        digest.update(eq)
        digest.update(value.toByteArray())
        digest.update(and)
    }
}