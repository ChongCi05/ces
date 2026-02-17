package cn.icofun.ckai.gateway.runtime.protocol

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.gateway.config.GrpcConfig
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import cn.icofun.ckai.gateway.runtime.protocol.support.GrpcChannelManager
import io.grpc.Channel
import io.grpc.Metadata
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import java.nio.charset.StandardCharsets

/**
 * gRPC 协议转换插件
 * 对齐 [GatewayConstants] 规范，消除 Biz 硬编码
 */
@Component
class GrpcTranscodingPlugin(
    private val grpcChannelManager: GrpcChannelManager,
    private val grpcConfig: GrpcConfig
) : GatewayPlugin {
    private val logger = LoggerFactory.getLogger(this::class.java)

    private val ERROR_JSON_BYTES = """{"code":500,"message":"gRPC Internal Error"}"""
        .toByteArray(StandardCharsets.UTF_8)

    override fun getName() = "GrpcTranscodingPlugin"

    override fun getOrder() = 5000

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val metadata = route?.metadata ?: emptyMap()

        val protocol = metadata[GatewayConstants.Core.Metadata.PROTOCOL] as? String

        if (!"grpc".equals(protocol, ignoreCase = true)) {
            return chain.execute(exchange)
        }

        val tenantId = CkContext.getTenantId()
        val traceId = CkContext.getTraceId()

        try {
            processGrpcInvoke(exchange, metadata)
        } catch (e: Exception) {
            logger.error("❌ [gRPC] Transcoding Failed | Tenant: $tenantId | Trace: $traceId | Error: ${e.message}")
            writeErrorResponse(exchange).awaitSingleOrNull()
        }
    }

    private suspend fun processGrpcInvoke(exchange: ServerWebExchange, metadata: Map<String, Any>) {
        val service = metadata[GatewayConstants.Core.Metadata.GRPC_SERVICE] as? String
        val method = metadata[GatewayConstants.Core.Metadata.GRPC_METHOD] as? String

        if (service.isNullOrBlank() || method.isNullOrBlank()) {
            throw IllegalArgumentException("gRPC Service or Method metadata missing")
        }

        // 对齐 gRPC 默认地址: Grpc.DEFAULT_HOST / DEFAULT_PORT
        val host = metadata["grpc_host"] as? String ?: grpcConfig.defaultHost
        val port = (metadata["grpc_port"] as? Number)?.toInt() ?: grpcConfig.defaultPort


        val jsonBody = exchange.attributes[GatewayConstants.Http.Context.CACHE_REQUEST_BODY] as? String ?: "{}"

        val channel = grpcChannelManager.getChannel(host, port)

        val grpcHeaders = Metadata().apply {
            val tenantKey = Metadata.Key.of(GatewayConstants.Http.Header.TENANT_ID, Metadata.ASCII_STRING_MARSHALLER)
            put(tenantKey, CkContext.getTenantId())

            val traceKey = Metadata.Key.of(GatewayConstants.Http.Header.TRACE_ID, Metadata.ASCII_STRING_MARSHALLER)
            put(traceKey, CkContext.getTraceId())
        }

        val responseJson = doDynamicInvoke(channel, service, method, jsonBody, grpcHeaders)

        writeJsonResponse(exchange, responseJson).awaitSingleOrNull()
    }

    private suspend fun doDynamicInvoke(
        channel: Channel,
        service: String,
        method: String,
        json: String,
        headers: Metadata
    ): String {
        // TODO: [P2] 集成 protostuff 或 google.protobuf.util.JsonFormat
        val currentTenant = CkContext.getTenantId()

        return """{"code":0,"data":{"tenant":"$currentTenant","service":"$service","echo":$json}}"""
    }

    /**
     * 响应写入逻辑
     */
    private fun writeJsonResponse(exchange: ServerWebExchange, json: String, statusCode: Int = 200): Mono<Void> {
        exchange.response.statusCode = HttpStatus.resolve(statusCode)
        exchange.response.headers.contentType = MediaType.APPLICATION_JSON
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        return exchange.response.writeWith(Mono.just(exchange.response.bufferFactory().wrap(bytes)))
    }

    private fun writeErrorResponse(exchange: ServerWebExchange): Mono<Void> {
        exchange.response.statusCode = HttpStatus.INTERNAL_SERVER_ERROR
        exchange.response.headers.contentType = MediaType.APPLICATION_JSON
        return exchange.response.writeWith(Mono.just(exchange.response.bufferFactory().wrap(ERROR_JSON_BYTES)))
    }
}