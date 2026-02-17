package cn.icofun.ckai.gateway.runtime.config

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class CacheConfig {

    @ConfigurationProperties(prefix = "ckai.gateway.cache.response")
    data class ResponseCacheProperties(
        val expireSeconds: Long = 60,
        val maxSize: Long = 5000
    )

    /**
     * 专用于 ResponseCachePlugin 的 L1 缓存
     * 特性：写后自动过期，到达上限自动淘汰
     */
    @Bean("responseL1Cache")
    fun responseL1Cache(properties: ResponseCacheProperties): Cache<String, String> {
        return Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(properties.expireSeconds))
            .maximumSize(properties.maxSize)
            .recordStats()
            .build()
    }

}