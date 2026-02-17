package cn.icofun.ckai.gateway.core.engine

import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import io.micrometer.core.instrument.MeterRegistry
import io.netty.handler.timeout.TimeoutException
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import org.springframework.web.server.ServerWebExchange

class PluginChain(
    private val plugins: List<GatewayPlugin>,
    private val index: Int = 0,
    private val meterRegistry: MeterRegistry
) {
    private val log = LoggerFactory.getLogger(this::class.java)
    private val timeoutMillis = GatewayConstants.Core.Plugin.DEFAULT_TIMEOUT_SEC * 1000L

    suspend fun execute(exchange: ServerWebExchange) {
        if (index >= plugins.size) {
            return
        }

        val plugin = plugins[index]
        val nextChain = PluginChain(plugins, index + 1, meterRegistry)

        if (shouldSkipSafe(plugin, exchange)) {
            return nextChain.execute(exchange)
        }

        val startNano = System.nanoTime()
        var pluginSuccess = false

        try {
            withTimeout(timeoutMillis) {
                plugin.execute(exchange, nextChain)
            }
            pluginSuccess = true
        } catch (e: Throwable) {
            handlePluginError(plugin, e, exchange, nextChain)
        } finally {
            val durationNano = System.nanoTime() - startNano
            recordPluginMetrics(plugin, durationNano, pluginSuccess)
        }
    }

    private fun recordPluginMetrics(plugin: GatewayPlugin, durationNano: Long, success: Boolean) {
        val durationMs = durationNano / 1_000_000.0
        val pluginName = plugin.getName()

        if (durationMs > 50.0) {
            log.warn("🐢 [Slow Plugin] {} took {} ms", pluginName, "%.2f".format(durationMs))
        }

        meterRegistry.timer("gateway.plugin.latency",
            "name", pluginName,
            "critical", plugin.isCritical().toString(),
            "status", if (success) "success" else "error"
        ).record(durationNano, java.util.concurrent.TimeUnit.NANOSECONDS)
    }

    private fun shouldSkipSafe(plugin: GatewayPlugin, exchange: ServerWebExchange): Boolean {
        return try {
            plugin.shouldSkip(exchange)
        } catch (_: Exception) {
            log.warn("⚠️ [Plugin] Skip check failed for {}, assuming false.", plugin.getName())
            false
        }
    }

    /**
     * 统一插件异常处理
     */
    private suspend fun handlePluginError(
        plugin: GatewayPlugin,
        error: Throwable,
        context: ServerWebExchange,
        nextChain: PluginChain
    ) {
        val pluginName = plugin.javaClass.simpleName

        when (error) {
            is TimeoutException -> {
                // 3. 对齐日志模版：WATCHDOG_PROBE 或自定义
                log.warn("⚠️ [Plugin] Timeout: {} exceeded {}s", pluginName, timeoutMillis)
            }

            else -> {
                // 4. 对齐 SYNC_FAILED 模版
                log.error("❌ [Plugin] Execution Failed: {} | Error: {}", pluginName, error.message)
            }
        }
        return if (plugin.isCritical()) {
            log.error("🛑 [Critical] Plugin {} failed, breaking chain.", pluginName)
            throw error
        } else {
            log.warn("💡 [Non-Critical] Plugin {} failed, skipping...", pluginName)
            nextChain.execute(context)
        }
    }
}