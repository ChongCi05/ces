package cn.icofun.ckai.gateway.runtime.transform

import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.utils.CkDispatchers
import cn.icofun.ckai.common.utils.CkExpressionEvaluator
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import tools.jackson.core.JsonToken
import tools.jackson.core.ObjectReadContext
import tools.jackson.core.ObjectWriteContext
import tools.jackson.core.json.JsonFactory
import java.io.OutputStream

@Service
class ResponseShaperEngine(
    private val ruleExecutor: CkExpressionEvaluator
) {
    private val jsonFactory = JsonFactory()

    /**
     * 核心重塑逻辑：利用虚拟线程处理流式变换
     * @param input 原始字节数组
     * @param outputStream 目标输出流
     * @param maskRules 字段脱敏规则（字段名 -> Aviator 表达式）
     * @param allowedFields 投影白名单
     * @param dlpRules DLP 过滤规则（Aviator 表达式列表，例如：reg_replace(val, 'regex', '******')）
     */
    suspend fun reshape(
        input: ByteArray,
        outputStream: OutputStream,
        maskRules: Map<String, String>,
        allowedFields: Set<String>,
        dlpRules: List<String> = emptyList()
    ) = withContext(CkDispatchers.Virtual) {
        if (input.isEmpty()) return@withContext

        val parser = jsonFactory.createParser(ObjectReadContext.empty(), input)
        val generator = jsonFactory.createGenerator(ObjectWriteContext.empty(), outputStream)

        try {
            while (parser.nextToken() != null) {
                val currentToken = parser.currentToken()

                if (currentToken == JsonToken.PROPERTY_NAME) {
                    val fieldName = parser.currentName()

                    // 1. 投影判定（BFF 核心：裁剪多余字段）
                    val isAllowed = allowedFields.isEmpty() ||
                            allowedFields.contains(fieldName) ||
                            GatewayConstants.Basic.Projection.ALWAYS_KEEP.contains(fieldName)
                    if (isAllowed) {
                        generator.copyCurrentEvent(parser) // 写入字段名
                        parser.nextToken()

                        if (parser.currentToken() == JsonToken.VALUE_STRING) {
                            var value = parser.valueAsString ?: ""

                            // --- [维度 2: 脱敏与 DLP 逻辑] ---
                            val maskExpr = maskRules[fieldName]
                            if (maskExpr != null) {
                                // A. 命中特定字段脱敏规则（Aviator 动态执行）
                                value = ruleExecutor.execute(maskExpr, mapOf("val" to value))?.toString() ?: "******"
                            } else if (dlpRules.isNotEmpty()) {
                                // B. 未命中脱敏，则进行全局 DLP 正则扫描（利用 Aviator 实现高效替换）
                                for (dlpExpr in dlpRules) {
                                    // 传入当前值进行 DLP 处理，例如调用 reg_replace 函数
                                    value = ruleExecutor.execute(dlpExpr, mapOf("val" to value))?.toString() ?: value
                                }
                            }
                            generator.writeString(value)
                        } else {
                            generator.copyCurrentStructure(parser)
                        }
                    }
                    // --- [维度 3: 增加穿透逻辑 (Drill Down)] ---
                    // 处理复杂的嵌套对象投影：保留字段名但不跳过其子节点内容
                    else if (GatewayConstants.Basic.Projection.DRILL_DOWN.contains(fieldName)) {
                        generator.writeName(fieldName)
                        parser.nextToken()
                        // 仅拷贝当前事件（如 START_OBJECT/START_ARRAY），后续子项继续进入外层循环判定
                        generator.copyCurrentEvent(parser)
                    } else {
                        // 裁剪：跳过未授权的字段及其所有子结构
                        parser.nextToken()
                        parser.skipChildren()
                    }
                } else {
                    generator.copyCurrentEvent(parser)
                }
            }
        } finally {
            generator.flush()
            parser.close()
            generator.close()
        }
    }
}