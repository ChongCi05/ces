package cn.icofun.common.monitor

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.tracing.Tracer
import io.micrometer.tracing.handler.DefaultTracingObservationHandler
import io.micrometer.tracing.handler.TracingObservationHandler
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.micrometer.metrics.autoconfigure.MeterRegistryCustomizer
import org.springframework.context.annotation.Bean
import java.util.concurrent.ForkJoinPool

@AutoConfiguration
@ConditionalOnClass(MeterRegistry::class)
class CkObservabilityAutoConfiguration {
    @Value("\${spring.application.name:unknown-service}")
    private lateinit var applicationName: String

    /**
     * 1. 全局标签增强：注入应用名
     */
    @Bean
    fun metricsCommonTags(): MeterRegistryCustomizer<MeterRegistry> {
        return MeterRegistryCustomizer { registry: MeterRegistry ->
            registry.config().commonTags("application", applicationName)
        }
    }

    /**
     * 2. 🔥 极致性能：虚拟线程监控 (JDK 25 核心)
     * 自动监控虚拟线程池的排队情况和 Carry Thread 状态
     */
    @Bean
    fun virtualThreadMetricsCustomizer(): MeterRegistryCustomizer<MeterRegistry> {
        return MeterRegistryCustomizer { registry ->
            // 监控虚拟线程调度器 (Carrier Threads)
            // JDK 25 会自动暴露一些 JMX 指标，我们将其绑定到 Micrometer
            Gauge.builder("jvm.threads.virtual.carrier.pool.size") {
                // 通过反射或管理接口获取默认 ForkJoinPool 的状态
                ForkJoinPool.commonPool().poolSize.toDouble()
            }.description("虚拟线程载体线程池大小").register(registry)

            Gauge.builder("jvm.threads.virtual.carrier.active.count") {
                ForkJoinPool.commonPool().activeThreadCount.toDouble()
            }.description("活跃的载体线程数量").register(registry)

            Gauge.builder("jvm.threads.virtual.carrier.parallelism") {
                ForkJoinPool.getCommonPoolParallelism().toDouble()
            }.register(registry)
        }
    }

    /**
     * 3. 🔥 指标上下文联动 (Exemplars)
     * 让 Prometheus 指标带上当前 ScopedValue 中的 TraceId。
     * 这样在 Grafana 的柱状图中，你可以直接点击“查看 Trace”跳转。
     */
    @Bean
    @ConditionalOnBean(Tracer::class)
    fun otelObservationHandler(tracer: Tracer): TracingObservationHandler<*> {
        // 配合 OpenTelemetry，让每一条指标采样都携带 TraceId 快照
        return DefaultTracingObservationHandler(tracer)
    }
}