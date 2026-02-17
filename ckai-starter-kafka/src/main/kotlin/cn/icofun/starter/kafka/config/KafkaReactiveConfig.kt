package cn.icofun.starter.kafka.config

import cn.icofun.starter.kafka.aspect.AuditLogAspect
import cn.icofun.starter.kafka.monitor.KafkaEventPublisher
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.StringSerializer
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.kafka.autoconfigure.KafkaProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import reactor.core.scheduler.Schedulers
import reactor.kafka.sender.KafkaSender
import reactor.kafka.sender.SenderOptions
import tools.jackson.databind.ObjectMapper
import java.util.concurrent.Executors

@AutoConfiguration
@EnableConfigurationProperties(KafkaProperties::class)
@ConditionalOnClass(KafkaSender::class)
@Import(KafkaEventPublisher::class, AuditLogAspect::class)
class KafkaReactiveConfig {
    @Bean
    fun kafkaSender(
        kafkaProperties: KafkaProperties,
    ): KafkaSender<String, String> {
        val props = kafkaProperties.buildProducerProperties().toMutableMap()
        props[ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java
        props[ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java

        val vtScheduler = Schedulers.fromExecutor(Executors.newVirtualThreadPerTaskExecutor())

        // 3. 构造响应式 Sender 配置
        val senderOptions = SenderOptions.create<String, String>(props)
            .maxInFlight(1024) // 🚀 T0 级性能优化：增加并行发送数
            .scheduler(vtScheduler)

        return KafkaSender.create(senderOptions)
    }

    @Bean
    fun auditLogAspect(
        publisher: KafkaEventPublisher,
        objectMapper: ObjectMapper
    ): AuditLogAspect {
        return AuditLogAspect(publisher, objectMapper)
    }
}