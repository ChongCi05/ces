package cn.icofun.ckai.gateway.runtime.traffic.loadbalancer

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.gateway.utils.CkExpressionEvaluator
import com.github.benmanes.caffeine.cache.Caffeine
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.reactor.mono
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.cloud.client.ServiceInstance
import org.springframework.cloud.client.loadbalancer.*
import org.springframework.cloud.loadbalancer.core.NoopServiceInstanceListSupplier
import org.springframework.cloud.loadbalancer.core.ReactorServiceInstanceLoadBalancer
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier
import org.springframework.http.HttpHeaders
import reactor.core.publisher.Mono
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * 灰度发布负载均衡器 (重构版)
 * 职责：结合健康检查、灰度版本 (Gray-Version) 以及权重 (Weight) 进行实例选择
 */
class GrayLoadBalancer(
    private val serviceInstanceListSupplierProvider: ObjectProvider<ServiceInstanceListSupplier>,
    private val serviceId: String,
    private val healthCheckManager: HealthCheckManager,
    private val ruleExecutor: CkExpressionEvaluator,
    private val meterRegistry: MeterRegistry
) : ReactorServiceInstanceLoadBalancer {

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val weightCache = Caffeine.newBuilder()
        .expireAfterAccess(10, TimeUnit.MINUTES) // 10分钟没被访问的实例权重自动清理
        .build<String, AtomicInteger>()

    private val weightMetrics = ConcurrentHashMap<String, Double>()

    private companion object {
        const val WARMUP_DURATION_MS = 600_000L // 10分钟预热期
        const val MIN_WARMUP_WEIGHT_RATE = 0.1 // 最少给 10% 流量，防止无法预热
        const val METRIC_NAME = "gateway.loadbalancer.instance.weight"
        const val METRIC_REQUEST_NAME = "gateway.loadbalancer.requests.total"
    }

    override fun choose(request: Request<*>): Mono<Response<ServiceInstance>> {
        val supplier = serviceInstanceListSupplierProvider.getIfAvailable { NoopServiceInstanceListSupplier() }

        val dataContext = request.context as? RequestDataContext
        val headers = dataContext?.clientRequest?.headers ?: HttpHeaders.EMPTY

        val tenantId = headers.getFirst(GatewayConstants.Http.Header.TENANT_ID) ?: GatewayConstants.Basic.DEFAULT
        val traceId = headers.getFirst(GatewayConstants.Http.Header.TRACE_ID) ?: GatewayConstants.Basic.UNKNOWN

        return mono(CkContext.asCoroutineElement(tenantId, traceId)) {
            val instances = supplier.get(request).next().awaitSingleOrNull() ?: emptyList()
            processInstanceSelection(instances, request)
        }.doOnNext { response ->
            if (response.hasServer()) {
                response.server?.let { recordActualSelection(it) }
            }
        }
    }

    private suspend fun processInstanceSelection(
        instances: List<ServiceInstance>,
        request: Request<*>?
    ): Response<ServiceInstance> {
        if (instances.isEmpty()) {
            logger.warn("⚠️ [LoadBalancer] No instances available for {}", serviceId)
            return EmptyResponse()
        }

        val candidates = instances.filter {
            healthCheckManager.isHealthy(it.instanceId ?: "${it.host}:${it.port}")
        }
        if (candidates.isEmpty()) return EmptyResponse()

        val tenantId = CkContext.getTenantId()
        val context = request?.context as? RequestDataContext
        val headers = context?.clientRequest?.headers ?: HttpHeaders.EMPTY

        val grayTarget = candidates.filter { instance ->
            val rule = instance.metadata?.get("gray_rule")
            if (!rule.isNullOrBlank()) {
                val env = mapOf(
                    "tenantId" to tenantId,
                    "userId" to (headers.getFirst(GatewayConstants.Http.Header.USER_ID) ?: "")
                )
                ruleExecutor.judge(rule, env)
            } else {
                val targetVersion = headers.getFirst(GatewayConstants.Http.Header.GRAY_VERSION)
                targetVersion != null && targetVersion == instance.metadata?.get(GatewayConstants.Core.Metadata.VERSION)
            }
        }

        val finalCandidates = grayTarget.ifEmpty {
            // 如果没有命中灰度，则只走非灰度实例 (即 version 为空的实例)
            candidates.filter { it.metadata?.get(GatewayConstants.Core.Metadata.VERSION).isNullOrBlank() }
        }.ifEmpty { candidates } // 如果还是空的，兜底走所有健康实例


        return DefaultResponse(selectBySmoothWeightedRoundRobin(finalCandidates))
    }

    private fun selectBySmoothWeightedRoundRobin(instances: List<ServiceInstance>): ServiceInstance {
        if (instances.size == 1) return instances[0]
        var bestInstance: ServiceInstance? = null
        var totalWeight = 0
        var maxCurrentWeight = Int.MIN_VALUE
        val now = System.currentTimeMillis()

        for (instance in instances) {
            val id = instance.instanceId ?: "${instance.host}:${instance.port}"
            val rawWeight = instance.metadata?.get(GatewayConstants.Core.Metadata.WEIGHT)?.toIntOrNull() ?: 100

            val effectiveWeight = calculateWarmupWeight(instance, rawWeight, now)

            updateWeightMetric(id, instance, effectiveWeight)

            val currentWeightAtomic = weightCache.get(id) { AtomicInteger(0) }
            val current = currentWeightAtomic.addAndGet(effectiveWeight)
            totalWeight += effectiveWeight
            if (current > maxCurrentWeight) {
                maxCurrentWeight = current
                bestInstance = instance
            }
        }

        if (bestInstance != null) {
            val id = bestInstance.instanceId ?: "${bestInstance.host}:${bestInstance.port}"
            weightCache.getIfPresent(id)?.addAndGet(-totalWeight)
            return bestInstance
        }

        return bestInstance ?: instances[0]
    }

    /**
     * 线性预热算法
     */
    private fun calculateWarmupWeight(instance: ServiceInstance, rawWeight: Int, now: Long): Int {
        val startTime = instance.metadata?.get("start_time")?.toLongOrNull() ?: return rawWeight
        val uptime = now - startTime

        if (uptime <= 0) return (rawWeight * MIN_WARMUP_WEIGHT_RATE).toInt()
        if (uptime >= WARMUP_DURATION_MS) return rawWeight

        // 计算预热比例
        val warmupRate = max(MIN_WARMUP_WEIGHT_RATE, uptime.toDouble() / WARMUP_DURATION_MS)
        return (rawWeight * warmupRate).toInt()
    }

    private fun updateWeightMetric(instanceId: String, instance: ServiceInstance, weight: Int) {
        val currentValue = weight.toDouble()
        weightMetrics[instanceId] = currentValue

        // 🚀 第一次见到该实例时，注册 Gauge
        // Gauge 会根据 instanceId 自动绑定，多次调用 .builder().register() 是幂等的
        Gauge.builder(METRIC_NAME) { weightMetrics[instanceId] ?: 0.0 }
            .tag("service", serviceId)
            .tag("instance", instanceId)
            .tag("version", instance.metadata?.get("version") ?: "stable")
            .description("Current effective weight of the service instance (considering warmup)")
            .register(meterRegistry)
    }

    private fun recordActualSelection(instance: ServiceInstance) {
        val id = instance.instanceId ?: "${instance.host}:${instance.port}"

        // 使用 Counter 记录请求次数
        Counter.builder(METRIC_REQUEST_NAME)
            .tag("service", serviceId)
            .tag("instance", id)
            .tag("version", instance.metadata?.get("version") ?: "stable")
            .description("Total number of requests routed to this instance")
            .register(meterRegistry)
            .increment() // 🚀 每次选中则自增 1
    }
}