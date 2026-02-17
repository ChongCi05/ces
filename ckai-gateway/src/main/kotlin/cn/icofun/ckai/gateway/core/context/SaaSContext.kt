package cn.icofun.ckai.gateway.core.context

import cn.icofun.ckai.api.model.constants.GatewayConstants

data class SaaSContext(
    val tenantId: String,
    val traceId: String,
    val tenantPlan: String = GatewayConstants.Basic.DEFAULT,
    val bizType: String = GatewayConstants.Basic.DEFAULT,
    val userId: String? = null,
    val attributes: Map<String, Any> = emptyMap()
)