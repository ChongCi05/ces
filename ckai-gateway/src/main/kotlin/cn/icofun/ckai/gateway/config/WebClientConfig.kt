package cn.icofun.ckai.gateway.config

import io.netty.channel.ChannelOption
import io.netty.handler.timeout.ReadTimeoutHandler
import io.netty.handler.timeout.WriteTimeoutHandler
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.web.reactive.function.client.WebClient
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import java.time.Duration

@Configuration
class WebClientConfig {

    @Bean
    fun webClientBuilder(): WebClient.Builder {
        val connectionProvider = ConnectionProvider.builder("gateway-pool")
            .maxConnections(5000) // 最大连接数，根据内存调整
            .pendingAcquireMaxCount(10000) // 队列不设限，靠超时控制
            .pendingAcquireTimeout(Duration.ofMillis(3000)) // 获取连接最长等待时间
            .maxIdleTime(Duration.ofSeconds(20)) // 空闲连接存活时间
            .maxLifeTime(Duration.ofMinutes(15)) // 连接最大生命周期（防止后端连接过载）
            .evictInBackground(Duration.ofSeconds(30)) // 后台自动清理
            .lifo() // 优先使用最近用过的连接，提高缓存热度
            .build()

        val httpClient = HttpClient.create(connectionProvider)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 3000) // 建立连接超时
            .responseTimeout(Duration.ofSeconds(10)) // 响应超时，防止拖慢网关
            .doOnConnected { conn ->
                conn.addHandlerLast(ReadTimeoutHandler(15)) // 读取超时
                conn.addHandlerLast(WriteTimeoutHandler(15)) // 写入超时
            }
            .compress(true)
            .keepAlive(true)

        return WebClient.builder()
            .clientConnector(ReactorClientHttpConnector(httpClient))
    }
}