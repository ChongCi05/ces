package cn.icofun.starter.kafka.monitor

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.model.dto.event.EventSchema
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import reactor.core.publisher.Mono
import reactor.kafka.sender.KafkaSender
import reactor.kafka.sender.SenderRecord
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Component
class KafkaEventPublisher(
    private val kafkaSender: KafkaSender<String, String>,      // WebFlux 网关使用
    private val objectMapper: ObjectMapper
) {
    private val logger = LoggerFactory.getLogger(KafkaEventPublisher::class.java)

    /**
     * 网关专用：异步非阻塞发送 (T0 性能级)
     */
    suspend fun publishReactive(topic: String, event: EventSchema) {
        val context = try { CkContext.get() } catch (_: Exception) { null }

        if (event.traceId.isBlank()) {
            event.traceId = context?.traceId ?: UUID.randomUUID().toString()
        }

        try {
            withTimeout(500) {
                val json = objectMapper.writeValueAsString(event)
                val key = context?.tenantId ?: "default"

                val record = SenderRecord.create(topic, null, System.currentTimeMillis(), key, json, null)
                kafkaSender.send(Mono.just(record)).then().awaitFirstOrNull()
            }
        } catch (e: Exception) {
            logger.error("⚠️ Kafka 发送失败 [Topic: {}, Trace: {}]: {}", topic, event.traceId, e.message)
        }
    }
}