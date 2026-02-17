package cn.icofun.common.redis.config

import cn.icofun.common.core.jackson.CkTimeModule
import cn.icofun.common.redis.aspect.CkLockAspect
import com.fasterxml.jackson.annotation.JsonAutoDetect
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer
import org.springframework.data.redis.serializer.StringRedisSerializer
import tools.jackson.databind.DefaultTyping
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator
import tools.jackson.datatype.jsr310.JavaTimeModule
import tools.jackson.module.kotlin.KotlinModule

@AutoConfiguration
@ConditionalOnClass(RedisTemplate::class)
@Import(CkLockAspect::class)
class CkRedisAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun redisTemplate(factory: RedisConnectionFactory): RedisTemplate<String, Any> {
        val objectMapper = JsonMapper.builder().apply {
            addModule(KotlinModule.Builder().build())
            addModule(JavaTimeModule())
            addModule(CkTimeModule())
            changeDefaultVisibility { it.withFieldVisibility(JsonAutoDetect.Visibility.ANY) }
            activateDefaultTyping(
                BasicPolymorphicTypeValidator.builder()
                    .allowIfBaseType(Any::class.java)
                    .build(),
                DefaultTyping.NON_FINAL
            )
        }.build()

        val jacksonSerializer = JacksonJsonRedisSerializer(objectMapper, Any::class.java)

        return RedisTemplate<String, Any>().apply {
            connectionFactory = factory
            val stringSerializer = StringRedisSerializer()
            keySerializer = stringSerializer
            hashKeySerializer = stringSerializer

            valueSerializer = jacksonSerializer
            hashValueSerializer = jacksonSerializer

            afterPropertiesSet()
        }
    }
}