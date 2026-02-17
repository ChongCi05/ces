package cn.icofun.ckai.gateway.runtime.protocol.support

import cn.icofun.ckai.gateway.config.GrpcConfig
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.RemovalListener
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.concurrent.TimeUnit

/**
 * gRPC 通道管理器
 * 100% 对齐常量池，实现连接复用与优雅停机
 */
@Service
class GrpcChannelManager(
    private val grpcConfig: GrpcConfig
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    private val channelCache = Caffeine.newBuilder()
        .expireAfterAccess(grpcConfig.expireHours, TimeUnit.HOURS)
        .maximumSize(grpcConfig.maxChannels)
        .removalListener(RemovalListener<String, ManagedChannel> { key, channel, cause ->
            logger.info("🔌 [gRPC] Connection Closed | Key: {} | Cause: {}", key, cause)
            channel?.shutdown()
        })
        .build<String, ManagedChannel>()

    /**
     * 获取或创建 gRPC 通道
     */
    fun getChannel(host: String, port: Int): ManagedChannel {
        val key = "$host:$port"

        return channelCache.get(key) {
            // 对齐 Observability.Log.SYNC_SUCCESS 风格日志
            logger.info("🔗 [gRPC] Creating new channel: {}", key)

            ManagedChannelBuilder.forAddress(host, port)
                .usePlaintext()
                .keepAliveTime(grpcConfig.keepAliveSeconds, TimeUnit.SECONDS)
                .build()
        }
    }

    /**
     * 容器销毁前的资源清理
     */
    @PreDestroy
    fun destroy() {
        logger.info("🛑 [System] Shutting down all gRPC channels...")

        channelCache.asMap().values.forEach { channel ->
            channel.shutdown()
            if (!channel.awaitTermination(5L, TimeUnit.SECONDS)) {
                channel.shutdownNow()
            }
        }
        channelCache.invalidateAll()
    }
}