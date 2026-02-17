package cn.icofun.ckai.gateway.runtime.traffic.control

import cn.icofun.ckai.common.utils.CkExpressionEvaluator
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicInteger

@Component
class AdaptiveThrottlingSystem(
    private val meterRegistry: MeterRegistry,
    private val ruleExecutor: CkExpressionEvaluator
) {
    private val log = LoggerFactory.getLogger(this::class.java)
    private val osBean = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
    private val threadBean = ManagementFactory.getThreadMXBean()

    // 🚀 压力因子：1.0 表示正常，值越小表示限流越严格
    @Volatile
    private var pressureFactor: Double = 1.0

    @Value("\${ckai.traffic.rule:process_cpu > 0.8 || system_cpu > 0.9 || threads > 2000 ? 0.1 : 1.0}")
    private var limitRuleScript: String = ""

    private val highPressureCounter = AtomicInteger(0)

    @Scheduled(fixedRate = 2000) // 每 2 秒巡检一次系统状态
    fun monitorSystemHealth() {

        val systemCpu = meterRegistry.find("system.cpu.usage").gauge()?.value() ?: 0.0
        val processCpu = meterRegistry.find("process.cpu.usage").gauge()?.value() ?: 0.0
        val threads = meterRegistry.find("jvm.threads.live").gauge()?.value() ?: 0.0

        val env = mapOf(
            "system_cpu" to systemCpu,
            "process_cpu" to processCpu,
            "threads" to threads.toInt()
        )

        try {


            val calculatedFactor = ruleExecutor.execute(limitRuleScript, env).toString().toDouble()
            if (calculatedFactor < 1.0) {
                if (highPressureCounter.incrementAndGet() >= 3) {
                    applyPressure(calculatedFactor, env)
                }
            } else {
                highPressureCounter.set(0)
                if (pressureFactor != 1.0) {
                    log.info("✅ [自适应限流] 系统负载恢复正常，解除限流。Env: $env")
                    pressureFactor = 1.0
                }
            }

        }catch (e: Exception) {
            log.error("❌ 限流规则执行失败，降级为全量放行", e)
            pressureFactor = 1.0
        }

    }

    private fun applyPressure(newFactor: Double, env: Map<String, Number>) {
        if (pressureFactor != newFactor) {
            pressureFactor = newFactor
            log.warn("⚠️ [自适应限流] 系统高负载！触发流量管制，放行比例: ${(pressureFactor * 100).toInt()}% | 指标: $env")
        }
    }

    fun getAdjustedLimit(baseLimit: Int): Int {
        return (baseLimit * pressureFactor).toInt().coerceAtLeast(1)
    }

    fun getPressureFactor(): Double = pressureFactor
}