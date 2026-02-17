package cn.icofun.ckai.gateway.runtime.security.support

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.reactor.mono
import kotlinx.coroutines.withContext
import org.springframework.http.server.PathContainer
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationResult
import org.springframework.security.authorization.ReactiveAuthorizationManager
import org.springframework.security.core.Authentication
import org.springframework.security.web.server.authorization.AuthorizationContext
import org.springframework.stereotype.Component
import org.springframework.web.util.pattern.PathPattern
import org.springframework.web.util.pattern.PathPatternParser
import reactor.core.publisher.Mono
import java.util.concurrent.ConcurrentHashMap

/**
 * 动态权限管理器 (响应式)
 * 100% 对齐重构版常量池，实现基于路径模式与规则类型的动态鉴权
 */
@Component
class DynamicAuthorizationManager(
    private val gatewayConfigProvider: GatewayConfigProvider
) : ReactiveAuthorizationManager<AuthorizationContext> {

    private val pathParser = PathPatternParser.defaultInstance
    private val whitelistPatterns = GatewayConstants.Auth.WHITELIST_OPS.map { pathParser.parse(it) }
    private val patternCache = ConcurrentHashMap<String, PathPattern>()

    override fun authorize(
        authentication: Mono<Authentication>,
        context: AuthorizationContext
    ): Mono<AuthorizationResult> {
        return mono(
            CkContext.asCoroutineElement(
                context.exchange.request.headers.getFirst(GatewayConstants.Http.Header.TENANT_ID) ?: "default",
                context.exchange.request.headers.getFirst(GatewayConstants.Http.Header.TRACE_ID) ?: "unknown"
            )
        ) {
            val exchange = context.exchange
            val pathContainer = PathContainer.parsePath(exchange.request.path.value())
            val requestMethod = exchange.request.method.name()

            if (whitelistPatterns.any { it.matches(pathContainer) }) {
                return@mono AuthorizationDecision(true)
            }

            val rules = gatewayConfigProvider.getSecurityRules().toList()

            val matchedRule = rules.firstOrNull { rule ->
                val pattern = patternCache.computeIfAbsent(rule.path) { pathParser.parse(it) }
                pattern.matches(pathContainer) &&
                        (rule.method.isNullOrBlank() || rule.method.equals(requestMethod, ignoreCase = true))
            }

            if (matchedRule == null) {
                AuthorizationDecision(false)
            } else {
                processDecision(authentication, matchedRule.type)
            }
        }.cast(AuthorizationResult::class.java)
    }

    private suspend fun processDecision(authentication: Mono<Authentication>, type: String): AuthorizationDecision {
        return when (type) {
            GatewayConstants.Auth.ConfigType.WHITELIST -> AuthorizationDecision(true)

            GatewayConstants.Auth.ConfigType.JWT,
            GatewayConstants.Auth.ConfigType.SIGN -> {
                val auth = withContext(Dispatchers.IO) {
                    authentication.onErrorResume { Mono.empty() }.block()
                } // 这里 block 是安全的，因为在 mono {} 块里
                AuthorizationDecision(auth?.isAuthenticated ?: false)
            }

            else -> AuthorizationDecision(false)
        }
    }
}