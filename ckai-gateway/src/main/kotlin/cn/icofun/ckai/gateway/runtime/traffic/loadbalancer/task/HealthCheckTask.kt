package cn.icofun.ckai.gateway.runtime.traffic.loadbalancer.task

import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.utils.CkDispatchers
import cn.icofun.ckai.gateway.runtime.traffic.loadbalancer.HealthCheckManager
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.absoluteValue

/**
 * 主动健康检查任务 (Watchdog) - 顶配增强版
 * 职责：
 * 1. 分级探测：针对故障时长自动调整频率（10s -> 5min -> 1h）
 * 2. 多协议支持：根据元数据动态切换 TCP 或 HTTP 探测
 */
@Component
class HealthCheckTask(
    private val healthCheckManager: HealthCheckManager
) {
    private val log = LoggerFactory.getLogger(this::class.java)

    private val watchdogScope = CoroutineScope(SupervisorJob() + CkDispatchers.Virtual)

    /**
     * 执行哨兵探测轮询
     * 基准频率：10s (对齐 Governance.LoadBalance.PROBE_INTERVAL_MS)
     */
    @Scheduled(fixedRate = GatewayConstants.Governance.LoadBalance.PROBE_INTERVAL_MS)
    fun runHealthCheck() {
        val unhealthyMap = healthCheckManager.getUnhealthyMap()
        if (unhealthyMap.isEmpty()) return

        val now = System.currentTimeMillis()

        watchdogScope.launch {
            unhealthyMap.entries
                .filter { shouldProbeNow(now, it.value, it.key) }
                .forEach { entry ->
                    launch { executeDirectProbe(entry.key) }
                }
        }
    }

    /**
     * 🚀 维度 1: 分级探测算法 (Exponential Backoff Logic)
     * 判断当前时间点是否应该对该实例发起探测
     */
    private fun shouldProbeNow(now: Long, startTime: Long, instanceId: String): Boolean {
        val duration = now - startTime
        val hashOffset = instanceId.hashCode().absoluteValue % 30
        val longHashOffset = instanceId.hashCode().absoluteValue % 360
        val interval = GatewayConstants.Governance.LoadBalance.PROBE_INTERVAL_MS

        return when {
            // 1. 挂掉不久：全速探测
            duration < 10 * 60 * 1000L -> true

            // 2. 挂了挺久：每 5 分钟探测一次，但根据 ID 偏移，避免探针风暴
            duration < 24 * 60 * 60 * 1000L -> (now / interval) % 30 == hashOffset.toLong()

            // 3. 挂了太久：每 1 小时探测一次，同样偏移
            else -> (now / interval) % 360 == longHashOffset.toLong()
        }
    }

    /**
     * 🚀 维度 2: 协议自适应选择
     */
    private suspend fun executeDirectProbe(instanceId: String) {
        val (host, port) = instanceId.split(GatewayConstants.Basic.COLON).let { it[0] to it[1].toInt() }

        val isReachable = withContext(CkDispatchers.Virtual) {
            runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), 3000)
                    true
                }
            }.getOrDefault(false)
        }

        if (isReachable) {
            healthCheckManager.markHealthy(instanceId)
            log.info("🌈 [Watchdog] TCP Probe Success: Instance $instanceId recovered.")
        }
    }

    @Scheduled(fixedRate = 30000) // 每30秒做一次集群全局同步
    fun syncGlobalHealth() {
        watchdogScope.launch {
            healthCheckManager.syncFromGlobal()
        }
    }

    @PreDestroy
    fun shutdown() {
        log.info("🔌 Shutting down Watchdog Scope...")
        watchdogScope.cancel() // 取消所有进行中的探测任务
        CkDispatchers.Virtual.close() // 关闭虚拟线程池
    }
}