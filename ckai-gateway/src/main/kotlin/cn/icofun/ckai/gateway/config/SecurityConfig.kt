package cn.icofun.ckai.gateway.config

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.context.CkContextElement
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.api.model.dto.response.StandardApiResponse
import cn.icofun.ckai.common.context.CkMdcContextElement
import cn.icofun.ckai.common.utils.JwtUtils
import cn.icofun.ckai.gateway.runtime.security.support.DynamicAuthorizationManager
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.reactor.mono
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity
import org.springframework.security.config.web.server.SecurityWebFiltersOrder
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.security.web.server.SecurityWebFilterChain
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.reactive.CorsConfigurationSource
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import tools.jackson.databind.ObjectMapper
import kotlin.coroutines.CoroutineContext

@Configuration
@EnableWebFluxSecurity
class SecurityConfig(
    private val jwtUtils: JwtUtils,
    private val objectMapper: ObjectMapper,
    private val dynamicAuthorizationManager: DynamicAuthorizationManager
) {
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    fun springSecurityFilterChain(http: ServerHttpSecurity): SecurityWebFilterChain {
        return http
            .csrf { it.disable() }
            .cors { it.disable() }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .headers { it.frameOptions { it1 -> it1.disable() } }
            .addFilterAt(ReactorJwtWebFilter(jwtUtils), SecurityWebFiltersOrder.AUTHENTICATION)
            .authorizeExchange { exchanges ->
                exchanges.pathMatchers(HttpMethod.OPTIONS).permitAll()
                exchanges.pathMatchers(*GatewayConstants.Auth.WHITELIST_OPS).permitAll()
                exchanges.anyExchange().access(dynamicAuthorizationManager)
            }
            .exceptionHandling { handling ->
                handling.authenticationEntryPoint { exchange, _ ->
                    mono(buildErrorContext(exchange)) {
                        writeErrorResponse(
                            exchange,
                            HttpStatus.UNAUTHORIZED,
                            GatewayConstants.I18n.Error.AUTH_TOKEN_INVALID
                        )
                    }
                }
                handling.accessDeniedHandler { exchange, _ ->
                    mono(buildErrorContext(exchange)) {
                        writeErrorResponse(
                            exchange,
                            HttpStatus.FORBIDDEN,
                            GatewayConstants.I18n.Error.AUTH_ACCESS_DENIED
                        )
                    }
                }
            }
            .build()
    }

    private suspend fun writeErrorResponse(exchange: ServerWebExchange, status: HttpStatus, msgKey: String): Void? {
        val response = exchange.response

        if (response.isCommitted) return null

        response.statusCode = status
        response.headers.contentType = MediaType.APPLICATION_JSON

        val traceId = CkContext.getTraceId()

        val apiResponse = StandardApiResponse.fail<Any>(status.value(), msgKey).apply {
            this.traceId = traceId
        }

        val bytes = objectMapper.writeValueAsBytes(apiResponse)
        val buffer = response.bufferFactory().wrap(bytes)
        return response.writeWith(Mono.just(buffer)).awaitSingleOrNull()
    }

    /**
     * 网关端 JWT 过滤器 (响应式)
     */
    class ReactorJwtWebFilter(private val jwtUtils: JwtUtils) : WebFilter {
        override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {

            val headers = exchange.request.headers
            val traceId = headers.getFirst(GatewayConstants.Http.Header.TRACE_ID) ?: "unknown"
            val tenantId = headers.getFirst(GatewayConstants.Http.Header.TENANT_ID) ?: GatewayConstants.Basic.DEFAULT

            val context = CkContextElement(tenantId, traceId) +
                    CkMdcContextElement(tenantId, traceId)

            return mono(context) {
                val token = extractToken(exchange)

                if (token.isNullOrBlank()) {
                    return@mono chain.filter(exchange).awaitSingleOrNull()
                }

                try {
                    val claims = jwtUtils.parseClaims(token)

                    val username = claims.subject
                    val tenantId = claims["tenantId"]?.toString() ?: GatewayConstants.Basic.DEFAULT
                    val userId = claims["userId"]?.toString() ?: username

                    if (username != null) {
                        val auth = UsernamePasswordAuthenticationToken(username, null, emptyList())

                        val mutatedRequest = exchange.request.mutate()
                            .header(GatewayConstants.Http.Header.USER_ID, userId)
                            .header(GatewayConstants.Http.Header.USER_NAME, username)
                            .header(GatewayConstants.Http.Header.TENANT_ID, tenantId)
                            .build()
                        val mutatedExchange = exchange.mutate().request(mutatedRequest).build()

                        return@mono chain.filter(mutatedExchange)
                            .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth))
                            .awaitSingleOrNull()
                    }
                } catch (_: Exception) {
                }
                return@mono chain.filter(exchange).awaitSingleOrNull()
            }
        }

        private fun extractToken(exchange: ServerWebExchange): String? {
            val authHeader = exchange.request.headers.getFirst(HttpHeaders.AUTHORIZATION)
            if (authHeader?.startsWith(GatewayConstants.Auth.JWT.PREFIX) == true) {
                return authHeader.substring(GatewayConstants.Auth.JWT.PREFIX_LEN).trim()
            }
            return exchange.request.cookies.getFirst(GatewayConstants.Http.Header.COOKIE_ADMIN_TOKEN)?.value
        }
    }

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val configuration = CorsConfiguration().apply {
            allowedOriginPatterns = listOf("*")
            allowedMethods = listOf("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH")
            allowedHeaders = listOf("*")
            allowCredentials = true
            maxAge = 3600L
        }
        return UrlBasedCorsConfigurationSource().apply { registerCorsConfiguration("/**", configuration) }
    }

    private fun buildErrorContext(exchange: ServerWebExchange): CoroutineContext {
        val headers = exchange.request.headers
        val traceId = headers.getFirst(GatewayConstants.Http.Header.TRACE_ID) ?: "unknown"
        val tenantId = headers.getFirst(GatewayConstants.Http.Header.TENANT_ID) ?: GatewayConstants.Basic.DEFAULT
        return CkContextElement(tenantId, traceId) + CkMdcContextElement(tenantId, traceId)
    }
}