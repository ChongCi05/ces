package cn.icofun.ckai.gateway.runtime.security

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import cn.icofun.ckai.common.utils.CkExpressionEvaluator
import cn.icofun.ckai.common.utils.IpUtils
import cn.icofun.ckai.common.utils.LocaleUtils
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange

/**
 * 身份认证与 Header 透传插件
 * 负责：
 * 1. 清理入站敏感 Header 防止身份伪造
 * 2. 校验 JWT 白名单
 * 3. 注入认证后的用户信息 (X-User-Id, X-User-Name)
 */
@Component
class AuthPlugin(
    private val gatewayConfigProvider: GatewayConfigProvider,
    private val ruleExecutor: CkExpressionEvaluator,
    private val redisTemplate: ReactiveStringRedisTemplate
) : GatewayPlugin {
    private val log = LoggerFactory.getLogger(this::class.java)

    override fun getName() = "AuthPlugin"
    override fun getOrder(): Int = -2000
    override fun isCritical(): Boolean = true

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val request = exchange.request

        // 1. 🕵️ 主动防御：检测身份伪造尝试
        // 如果外部请求携带了内部专用 Header (User-Id)，视为攻击
        if (request.headers.containsHeader(GatewayConstants.Http.Header.USER_ID)) {
            val ip = IpUtils.getClientIp(exchange)
            log.warn("⚠️ [Security] Header Forgery Detected! IP: {}", ip)
            // 增加 20 风险分
            redisTemplate.opsForValue().increment("ckai:sec:risk:$ip", 20).subscribe()
        }

        val whitelistScript = gatewayConfigProvider.getAuthWhitelistScript() // 假设配置中心有这个字段

        val isWhitelisted = if (!whitelistScript.isNullOrBlank()) {
            val env = mapOf(
                "path" to request.uri.path,
                "method" to request.method.name(),
                "tenantId" to CkContext.getTenantId()
            )
            ruleExecutor.judge(whitelistScript, env)
        } else false

        if (isWhitelisted) {
            return chain.execute(exchange)
        }

        val authentication = ReactiveSecurityContextHolder.getContext()
            .mapNotNull { it.authentication }
            .filter { it.isAuthenticated }
            .awaitSingleOrNull()

        val localeStr = LocaleUtils.getValidLocale(exchange, arrayOf("common")).toString()


        val finalRequest = request.mutate().headers { headers ->
            // 清理敏感头
            headers.remove(GatewayConstants.Http.Header.USER_ID)
            headers.remove(GatewayConstants.Http.Header.USER_NAME)

            // 注入 Locale
            headers.set(GatewayConstants.Http.Header.LOCALE, localeStr)

            // 注入认证信息
            if (authentication != null) {
                headers.set(GatewayConstants.Http.Header.USER_ID, authentication.name)
                headers.set(GatewayConstants.Http.Header.USER_NAME, authentication.name)
            }
        }.build()

        chain.execute(exchange.mutate().request(finalRequest).build())
    }
}