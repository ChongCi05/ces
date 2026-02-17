package cn.icofun.saas.starter.monitor

import cn.icofun.common.core.model.dto.monitor.GatewayAccessLogDTO
import cn.icofun.common.core.model.dto.monitor.GatewayAttackLogDTO
import cn.icofun.common.core.provider.LogProvider
import cn.icofun.common.core.utils.CkDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.stereotype.Component
import kotlin.text.get

@Component
class ConsoleLogProvider : LogProvider, DisposableBean {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val logScope = CoroutineScope(CkDispatchers.Virtual + SupervisorJob())

    override suspend fun saveAccessLog(log: GatewayAccessLogDTO) {
        logScope.launch {
            logger.info(
                "📝 [Access] Trace: {} | Path: {} | Status: {} | Cost: {}ms",
                log.traceId, log.requestPath, log.responseStatus, log.duration
            )
        }
    }

    override suspend fun saveAttackLog(log: GatewayAttackLogDTO) {
        logScope.launch {
            logger.warn(
                "🛡️ [Attack] Rule: {} | IP: {} | Type: {} | URI: {}",
                log.ruleName, log.clientIp, log.attackType, log.requestUri
            )
        }
    }

    override fun destroy() {
        // 应用关闭时，等待正在进行的日志任务（给 5 秒宽限期）
        runBlocking {
            withTimeoutOrNull(5000) {
                logScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
        logger.info("♻️ ConsoleLogProvider 已安全关闭")
    }
}