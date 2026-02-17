package cn.icofun.saas.starter.monitor

import cn.icofun.common.core.provider.MonitorProvider
import cn.icofun.common.core.utils.CkDispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

@Component
class DefaultMonitorProvider(
    private val objectMapper: ObjectMapper
) : MonitorProvider {
    private val logger = LoggerFactory.getLogger(this::class.java)

    private companion object {
        const val STATUS_CLOSED = 0
    }

    override suspend fun getRouteStatus(routeId: String): Int = STATUS_CLOSED

    override suspend fun recordMetrics(routeId: String, path: String, status: Int, duration: Long, tenantId: String) {
        if (logger.isDebugEnabled) {
            logger.debug("📊 [Metrics] Route: {} | Path: {} | Status: {} | Cost: {}ms", routeId, path, status, duration)
        }
    }

    override suspend fun tryCloseCircuit(routeId: String) {

    }

    override suspend fun recordSystemAudit(
        configId: String,
        configType: String, // 接收枚举
        action: String,         // 接收枚举
        details: Any                 // 接收对象
    ) = withContext(CkDispatchers.Virtual) {
        val detailsJson = try {
            details as? String ?: objectMapper.writeValueAsString(details)
        } catch (_: Exception) {
            details.toString() // 兜底
        }
        logger.info(
            "[Audit] 📋 Type: {} | Action: {} | ID: {} | Details: {}",
            configType,
            action,
            configId,
            detailsJson
        )
    }
}