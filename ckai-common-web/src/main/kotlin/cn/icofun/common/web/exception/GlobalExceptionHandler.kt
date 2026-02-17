package cn.icofun.common.web.exception

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.exception.BusinessException
import cn.icofun.common.core.model.constants.GatewayConstants
import cn.icofun.common.core.result.R
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.validation.BindException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.NoHandlerFoundException

/**
 * 全局异常翻译官
 * 职责：捕获所有异常 -> 翻译 I18n -> 包装成 R 返回
 */
@RestControllerAdvice
class GlobalExceptionHandler(
    private val messageSource: MessageSource
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 1. 捕获自定义业务异常 (BusinessException)
     */
    @ExceptionHandler(BusinessException::class)
    fun handleBusinessException(e: BusinessException): ResponseEntity<R<Void>> {
        val message = getI18nMessage(e.errorCode.message, e.args)
        log.warn(
            "业务异常 [TraceId: {}]: {} (Code: {})",
            CkContext.getTraceId(), message, e.code
        )
        return ResponseEntity
            .status(e.httpStatus)
            .body(R.fail(e.code, message))
    }

    /**
     * 2. 捕获参数校验异常 (@NotNull, @NotBlank)
     */
    @ExceptionHandler(MethodArgumentNotValidException::class, BindException::class)
    fun handleValidationException(e: Exception): ResponseEntity<R<Void?>> {
        val fieldError = when (e) {
            is MethodArgumentNotValidException -> e.bindingResult.fieldError
            is BindException -> e.bindingResult.fieldError
            else -> null
        }

        val msg = fieldError?.defaultMessage ?: getI18nMessage(GatewayConstants.I18n.Error.PARAM_MISSING)
        log.warn("参数校验失败 [TraceId: {}]: {}", CkContext.getTraceId(), msg)

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(R.fail(400, msg))
    }

    /**
     * 3. 捕获 404 (需开启 spring.mvc.throw-exception-if-no-handler-found)
     */
    @ExceptionHandler(NoHandlerFoundException::class)
    fun handle404(e: NoHandlerFoundException): ResponseEntity<R<Void?>> {
        val msg = "Path not found: ${e.requestURL}"
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(R.fail(404, msg))
    }

    /**
     * 4. 捕获所有未知异常 (兜底)
     */
    @ExceptionHandler(Exception::class)
    fun handleException(e: Exception?, request: HttpServletRequest): ResponseEntity<R<Void?>> {
        log.error(
            "系统未知异常 [TraceId: {}] [URL: {}]",
            CkContext.getTraceId(), request.requestURI, e
        )
        val message = getI18nMessage(GatewayConstants.I18n.Error.GENERIC)

        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(R.fail(500, message))
    }

    // --- Helper ---
    private fun getI18nMessage(code: String, args: Array<out Any>? = null): String {
        return try {
            messageSource.getMessage(code, args, LocaleContextHolder.getLocale())
        } catch (_: Exception) {
            // 如果翻译失败，直接返回 code
            code
        }
    }
}