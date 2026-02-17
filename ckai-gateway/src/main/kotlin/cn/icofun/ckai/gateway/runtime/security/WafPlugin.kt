package cn.icofun.ckai.gateway.runtime.security

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.api.model.dto.monitor.GatewayAttackLogDTO
import cn.icofun.ckai.api.model.dto.monitor.WafRuleDto
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import cn.icofun.ckai.common.monitor.LogProvider
import cn.icofun.ckai.common.utils.CkExpressionEvaluator
import cn.icofun.ckai.common.utils.IpUtils
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * WAF 核心插件 (重构版)
 * 职责：拦截 SQL 注入、XSS 攻击、脚本木马等 Web 风险
 */
@Component
class WafPlugin(
    private val gatewayConfigProvider: GatewayConfigProvider,
    private val meterRegistry: MeterRegistry,
    private val ruleExecutor: CkExpressionEvaluator,
    private val logProvider: LogProvider
) : GatewayPlugin {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val regexCache = ConcurrentHashMap<String, Regex>()

    private val WAF_RESPONSE_BYTES =
        """{"code":403,"message":"${GatewayConstants.I18n.Error.SECURE_IP_DENIED}","data":null}""".toByteArray(
            StandardCharsets.UTF_8
        )

    override fun getName(): String = "WafPlugin"
    override fun getOrder(): Int = -1900
    override fun isCritical(): Boolean = true

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val allRules = gatewayConfigProvider.getWafRules().toList()
        if (allRules.isEmpty()) return chain.execute(exchange)

        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val routeId = route?.id ?: GatewayConstants.Basic.UNKNOWN

        val tenantId = CkContext.getTenantId()

        val lazyContext = LazyWafContext(exchange, tenantId)

        val rulesMap = allRules.groupBy { it.matchField.uppercase() }

        val matchedRule = withContext(Dispatchers.Default) {
            checkRules(rulesMap, lazyContext)
        }

        if (matchedRule != null) {
            handleBlock(exchange, matchedRule, lazyContext.rawRequestSnippet, routeId)
        } else {
            chain.execute(exchange)
        }
    }

    private fun checkRules(rulesMap: Map<String, List<WafRuleDto>>, context: LazyWafContext): WafRuleDto? {
        // 优先检查 URI 和 QUERY (轻量级)
        for ((field, rules) in rulesMap) {
            val input = context.get(field)
            if (input.isBlank()) continue

            for (rule in rules) {
                val isMatch = if (!rule.expression.isNullOrBlank()) {
                    ruleExecutor.judge(rule.expression!!, context.toMap())
                } else {
                    getCachedRegex(rule.pattern).containsMatchIn(input)
                }
                if (isMatch) return rule
            }
        }
        return null
    }

    /**
     * 核心拦截处理：日志、监控、审计三管齐下
     */
    private suspend fun handleBlock(exchange: ServerWebExchange, rule: WafRuleDto, body: String, routeId: String) {
        val request = exchange.request
        val traceId = request.headers.getFirst(GatewayConstants.Http.Header.TRACE_ID) ?: GatewayConstants.Basic.UNKNOWN

        logger.warn("🛑 [WAF] Blocked | Rule: {} | Route: {} | Trace: {}", rule.ruleName, routeId, traceId)

        // 异步埋点与审计
        meterRegistry.counter("gateway.waf.blocked", "rule", rule.ruleName).increment()

        val attackLog = GatewayAttackLogDTO(
            traceId = traceId,
            ruleId = rule.id,
            ruleName = rule.ruleName,
            attackType = rule.ruleType,
            clientIp = exchange.request.remoteAddress?.address?.hostAddress ?: "unknown",
            requestUri = exchange.request.uri.path,
            requestMethod = request.method.name(),
            rawRequest = if (body.length > 1024) body.take(1024) + "..." else body
        )

        logProvider.saveAttackLog(attackLog)

        failFastResponse(exchange)
    }

    private suspend fun failFastResponse(exchange: ServerWebExchange) {
        with(exchange.response) {
            statusCode = HttpStatus.FORBIDDEN
            headers.contentType = MediaType.APPLICATION_JSON
            val buffer = bufferFactory().wrap(WAF_RESPONSE_BYTES)
            writeWith(Mono.just(buffer)).awaitSingleOrNull()

        }
    }

    private fun getCachedRegex(pattern: String): Regex {
        return regexCache.computeIfAbsent(pattern) {
            Regex(it, setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
        }
    }

    /**
     * ⚡️ 核心优化类：懒加载上下文
     */
    class LazyWafContext(
        private val exchange: ServerWebExchange,
        private val tenantId: String // ✅ 3. 新增 tenantId 字段
    ) {
        private val request = exchange.request

        // 缓存计算结果，防止重复计算
        private val cache = HashMap<String, String>()

        fun get(field: String): String = cache.getOrPut(field) { compute(field) }

        // 用于 Aviator 脚本的 map 视图 (只读)
        fun toMap(): Map<String, Any> = object : HashMap<String, Any>() {
            override fun get(key: String): Any = this@LazyWafContext.get(key)
        }

        // 仅在报警时获取原始请求片段
        val rawRequestSnippet: String
            get() = (exchange.attributes[GatewayConstants.Http.Context.CACHE_REQUEST_BODY] as? String ?: "").take(1024)

        private fun compute(field: String): String {
            return when (field) {
                "URI" -> normalize(request.uri.path)
                "QUERY" -> normalize(request.uri.query ?: "")
                "BODY" -> {
                    // 最重的操作，除非规则要求，否则绝不执行
                    val body = exchange.attributes[GatewayConstants.Http.Context.CACHE_REQUEST_BODY] as? String ?: ""
                    normalize(if (body.length > 4096) body.take(4096) else body)
                }

                "HEADERS" -> normalize(request.headers.toString())
                "METHOD" -> request.method.name()
                "IP" -> IpUtils.getClientIp(exchange)
                "TENANT_ID" -> tenantId
                else -> ""
            }
        }

        private fun normalize(input: String): String {
            if (input.isBlank()) return ""
            var result = input
            // 限制循环次数防止 DoS
            var depth = 0
            while (depth < 2 && (result.contains("%") || result.contains("+"))) {
                try {
                    val decoded = URLDecoder.decode(result, StandardCharsets.UTF_8)
                    if (decoded == result) break
                    result = decoded
                } catch (_: Exception) {
                    break
                }
                depth++
            }
            return result.lowercase().replace(Regex("[\\s\\r\\n]+"), " ").trim()
        }
    }
}