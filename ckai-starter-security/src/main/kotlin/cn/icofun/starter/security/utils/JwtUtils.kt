package cn.icofun.starter.security.utils

import cn.icofun.common.core.context.SaaSContextData
import cn.icofun.common.core.exception.BusinessException
import cn.icofun.common.core.exception.GlobalErrorCode
import cn.icofun.common.core.model.constants.GatewayConstants
import cn.icofun.common.core.utils.CkDispatchers
import cn.icofun.starter.security.config.JwtProperties
import io.jsonwebtoken.Claims
import io.jsonwebtoken.ExpiredJwtException
import io.jsonwebtoken.JwtParser
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.SecretKey

/**
 * 通用 JWT 工具类 (MVC & WebFlux 均可使用)
 * 移除 Mono 依赖，改为纯同步方法。
 */
@Component
class JwtUtils(
    private val jwtProperties: JwtProperties
) {

    private class JwtState(
        val secretStr: String,
        val key: SecretKey,
        val parser: JwtParser
    )

    private val state = AtomicReference<JwtState>()

    private fun getState(): JwtState {
        val configSecret = jwtProperties.secret
        return state.updateAndGet{ current->
            if (current != null && current.secretStr == configSecret) {
                current
            } else {
                val newKey = Keys.hmacShaKeyFor(configSecret.toByteArray(StandardCharsets.UTF_8))
                val newParser = Jwts.parser().verifyWith(newKey).build()
                JwtState(configSecret, newKey, newParser)
            }
        }

    }

    suspend fun parseClaims(token: String?): Claims = withContext(CkDispatchers.Virtual) {
        if (token.isNullOrBlank()) throw BusinessException(GlobalErrorCode.UNAUTHORIZED)
        try {
            getState().parser.parseSignedClaims(token.trim()).payload
        } catch (_: ExpiredJwtException) {
            throw BusinessException(GlobalErrorCode.TOKEN_EXPIRED)
        } catch (_: Exception) {
            throw BusinessException(GlobalErrorCode.UNAUTHORIZED)
        }
    }

    suspend fun parseToContext(token: String?): SaaSContextData = withContext(CkDispatchers.Virtual) {
        if (token.isNullOrBlank()) throw BusinessException(GlobalErrorCode.UNAUTHORIZED)

        try {
            val claims = getState().parser.parseSignedClaims(token.trim()).payload

            // 转换为标准上下文模型
            SaaSContextData(
                userId = claims["userId"]?.toString(),
                userName = claims.subject,
                tenantId = claims["tenantId"]?.toString() ?: GatewayConstants.Basic.DEFAULT_TENANT_ID,
                traceId = claims.id // 使用 JWT ID 作为 TraceId 的来源之一
            )
        } catch (_: ExpiredJwtException) {
            throw BusinessException(GlobalErrorCode.TOKEN_EXPIRED)
        } catch (_: Exception) {
            throw BusinessException(GlobalErrorCode.UNAUTHORIZED)
        }
    }
}