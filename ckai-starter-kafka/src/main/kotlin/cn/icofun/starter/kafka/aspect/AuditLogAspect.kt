package cn.icofun.starter.kafka.aspect

import cn.icofun.common.core.annotation.AuditLog
import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.event.AuditLogEvent
import cn.icofun.common.core.utils.CkSpelUtils
import cn.icofun.starter.kafka.monitor.KafkaEventPublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import tools.jackson.databind.ObjectMapper
import java.time.LocalDateTime
import java.util.concurrent.Executors

@Aspect
class AuditLogAspect(
    private val publisher: KafkaEventPublisher,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val scope = CoroutineScope(Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher())

    @Around("@annotation(auditLog)")
    fun around(point: ProceedingJoinPoint, auditLog: AuditLog): Any? {
        val beginTime = System.currentTimeMillis()
        var result: Any? = null
        var exception: Exception? = null

        try {
            // 执行业务方法
            result = point.proceed()
            return result
        } catch (e: Exception) {
            exception = e
            throw e
        } finally {
            // 无论成功失败，都记录日志 (异步发布事件，不阻塞业务)
            val cost = System.currentTimeMillis() - beginTime

            val traceIdSnapshot = CkContext.getTraceId() ?: ""
            val tenantIdSnapshot = CkContext.getTenantId()
            val userIdSnapshot = CkContext.getUserId()
            val userNameSnapshot = CkContext.get().userName

            scope.launch {
                handleLog(
                    point,
                    auditLog,
                    result,
                    exception,
                    cost,
                    traceIdSnapshot,
                    tenantIdSnapshot,
                    userIdSnapshot,
                    userNameSnapshot
                )
            }
        }
    }

    private suspend fun handleLog(
        point: ProceedingJoinPoint,
        auditLog: AuditLog,
        result: Any?,
        ex: Exception?,
        cost: Long,
        traceId: String,
        tenantId: String?,
        userId: String?,
        userName: String?
    ) {
        try {
            // 1. 解析 SpEL 内容
            val content = CkSpelUtils.parse(point, auditLog.content)

            val event = AuditLogEvent(
                module = auditLog.module,
                action = auditLog.action,
                content = content,
                method = point.signature.declaringTypeName + "." + point.signature.name,
                executeTime = cost,
                createTime = LocalDateTime.now(),
                status = if (ex == null) 1 else 0,
                errorMsg = ex?.message?.take(500),
                traceId = traceId, // 必传非空
                tenantId = tenantId,
                userId = userId,
                userName = userName
            )

            // 3. 处理参数和返回值 (截断防止过大)
            if (auditLog.saveParams) {
                event.requestParams = objectMapper.writeValueAsString(point.args).take(2000)
            }
            if (auditLog.saveResult && result != null) {
                event.responseResult = objectMapper.writeValueAsString(result).take(2000)
            }

            publisher.publishReactive("ckai-audit-log", event)
        } catch (e: Exception) {
            log.error("记录审计日志失败", e)
        }
    }
}