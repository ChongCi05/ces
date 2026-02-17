package cn.icofun.common.core.config

import cn.icofun.common.core.i18n.CkI18nProperties
import cn.icofun.common.core.jackson.CkTimeModule
import cn.icofun.common.core.listener.CkDataBus
import cn.icofun.common.core.props.SaaSProperties
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.ser.std.ToStringSerializer
import tools.jackson.datatype.jsr310.JavaTimeModule
import tools.jackson.module.kotlin.KotlinModule

@AutoConfiguration
@EnableConfigurationProperties(SaaSProperties::class, CkI18nProperties::class) // 激活属性配置
@Import(CkDataBus::class) // 强制导入内部总线
class CkCoreAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    fun ckTimeModule(): CkTimeModule = CkTimeModule()

    /**
     * 2. Jackson 序列化标准化定制
     * - Long 类型转 String：防止前端 JavaScript 丢失大整数精度
     * - LocalDateTime 格式化：统一 yyyy-MM-dd HH:mm:ss
     */
    @Bean
    @Primary
    fun objectMapper(): ObjectMapper {
        return JsonMapper.builder()
            .addModule(JavaTimeModule())
            .addModule(CkTimeModule())
            .addModule(KotlinModule.Builder().build())
            .addModule(SimpleModule().apply {
                addSerializer(Long::class.java, ToStringSerializer.instance)
                addSerializer(Long::class.javaPrimitiveType!!, ToStringSerializer.instance)
            })
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
            .build()
    }
}