package cn.icofun.ckai.gateway.runtime.bff

import cn.icofun.ckai.gateway.config.BffProperties
import com.googlecode.aviator.AviatorEvaluator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.cloud.context.config.annotation.RefreshScope
import org.springframework.data.redis.core.ReactiveRedisTemplate
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.util.MultiValueMap
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.awaitBody
import java.util.concurrent.ConcurrentHashMap

@Component
@RefreshScope
class BffOrchestratorEngine(
    private val webClientBuilder: WebClient.Builder,
    private val redisTemplate: ReactiveRedisTemplate<String, String>,
    private val bffProperties: BffProperties
) {
    private val log = LoggerFactory.getLogger(this::class.java)

    suspend fun orchestrate(request: BffRequest, externalContext: Map<String, Any>): OrchestrationResult =
        coroutineScope {
            val context = ConcurrentHashMap(externalContext)
            val failures = ConcurrentHashMap<String, String>() // 🚀 新增：收集错误记录
            val taskJobs = mutableMapOf<String, Deferred<Any?>>()


            // 🚀 1. 递归构建任务流
            request.tasks.forEach { (taskId, config) ->
                taskJobs[taskId] = async(start = CoroutineStart.LAZY) {
                    try {
                        executeTask(taskId, config, taskJobs, context)
                    } catch (e: Exception) {
                        val errorMsg = e.message ?: "Unknown Error"
                        failures[taskId] = errorMsg // 🚀 记录具体的任务失败原因
                        null
                    }
                }
            }

            // 🚀 2. 并行触发所有顶层任务
            request.tasks.keys.forEach { taskJobs[it]?.start() }

            // 3. 等待所有结果完成
            OrchestrationResult(
                data = taskJobs.mapValues { it.value.await() },
                failures = failures
            )
        }

    private suspend fun executeTask(
        taskId: String,
        config: TaskConfig,
        allJobs: Map<String, Deferred<Any?>>,
        context: ConcurrentHashMap<String, Any>
    ): Any? {
        // A. 依赖等待逻辑
        config.dependsOn?.let { parentId ->
            allJobs[parentId]?.await() ?: log.warn("Parent task $parentId not found")
        }

        // B. Aviator 条件判定 (动态逻辑处理)
        if (config.condition != null) {
            val shouldExecute = AviatorEvaluator.execute(config.condition, context) as Boolean
            if (!shouldExecute) return null
        }

        // C. 参数动态映射 (利用 Aviator 提取上下文变量)
        val resolvedParams = config.params.mapValues { (_, value) ->
            if (value.toString().contains("user.")) {
                AviatorEvaluator.execute(value.toString(), context)
            } else value
        }

        val serviceUrl = bffProperties.mappings[config.service] ?: run {
            log.error("❌ Service mapping not found for: {}", config.service)
            return mapOf("error" to "Service Not Found")
        }

        val cacheKey = "bff:cache:${config.service}:${resolvedParams.hashCode()}"
        val cachedData = redisTemplate.opsForValue().get(cacheKey).awaitSingleOrNull()
        if (cachedData != null) {
            log.info("⚡ [BFF-Accelerator] Cache Hit for task: {}", taskId)
            context[taskId] = cachedData
            return cachedData
        }

        return try {
            val result = webClientBuilder.build()
                .get()
                .uri(serviceUrl) { uriBuilder ->
                    uriBuilder.queryParams(toParams(resolvedParams)).build()
                }
                .retrieve()
                .awaitBody<Any>()

            // 🚀 E. 结果存入上下文，供后续依赖任务使用
            context[taskId] = result
            result
        } catch (e: Exception) {
            log.error("❌ Task $taskId failed: ${e.message}")
            context[taskId] = e.message ?: "Unknown Error" // 记录错误原因
            null
        }
    }

    /**
     * 🚀 修复 Argument type mismatch 报错
     * 将 Map<String, Any> 转换为 WebClient 期望的 MultiValueMap<String, String>
     */
    private fun toParams(params: Map<String, Any>): MultiValueMap<String, String> {
        val multiMap = LinkedMultiValueMap<String, String>()
        params.forEach { (k, v) ->
            multiMap.add(k, v.toString())
        }
        return multiMap
    }
}

// DSL 数据模型
data class BffRequest(val tasks: Map<String, TaskConfig>)
data class TaskConfig(
    val service: String,
    val dependsOn: String? = null,
    val condition: String? = null,
    val params: Map<String, Any> = emptyMap()
)

data class OrchestrationResult(
    val data: Map<String, Any?>,
    val failures: Map<String, String>
)