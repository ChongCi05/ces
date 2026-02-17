package cn.icofun.common.web.advice

import cn.icofun.common.core.result.R
import org.springframework.core.MethodParameter
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.StringHttpMessageConverter
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice
import tools.jackson.databind.ObjectMapper

/**
 * 响应自动包装器
 * 作用：Controller 直接返回 User 对象，前端收到的自动变成 { code: 200, data: {User...} }
 */
@RestControllerAdvice
class ResponseAdvice(
    private val objectMapper: ObjectMapper
) : ResponseBodyAdvice<Any> {

    /**
     * 哪些接口需要包装？
     */
    override fun supports(returnType: MethodParameter, converterType: Class<out HttpMessageConverter<*>>): Boolean {
        // 1. 如果已经包装过了 (返回就是 R)，不再包装
        if (R::class.java.isAssignableFrom(returnType.parameterType)) {
            return false
        }

        val packageName = returnType.declaringClass.packageName
        val ignorePackages = listOf(
            "org.springframework.boot.actuate",
            "org.springdoc",
            "io.swagger"
        )
        return ignorePackages.none { packageName.startsWith(it) }
    }

    override fun beforeBodyWrite(
        body: Any?,
        returnType: MethodParameter,
        selectedContentType: MediaType,
        selectedConverterType: Class<out HttpMessageConverter<*>>,
        request: ServerHttpRequest,
        response: ServerHttpResponse
    ): Any? {

        if (body is R<*>) return body

        if (selectedConverterType == StringHttpMessageConverter::class.java || body is String) {
            return objectMapper.writeValueAsString(R.success(body))
        }

        return R.success(body)
    }
}