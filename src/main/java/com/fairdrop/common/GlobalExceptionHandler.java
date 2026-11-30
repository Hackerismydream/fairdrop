package com.fairdrop.common;

import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 统一错误响应：Problem Details（application/problem+json），额外带一个 code 字段。
 * Spring MVC 自带的异常（404、405、请求体解析失败等）由父类处理，格式相同。
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ProblemDetail> handleBiz(BizException e) {
        ProblemDetail body = problem(e.status(), e.code(), e.getMessage());
        e.properties().forEach(body::setProperty);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(e.status());
        if (e.retryAfterSeconds() != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfterSeconds()));
        }
        return builder.body(body);
    }

    /**
     * 参数校验失败。只返回字段名和提示，不回显用户填的值：证件号这类字段不能出现在响应和日志里。
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fieldError(fe.getField(), fe.getDefaultMessage()))
                .toList();
        return invalidRequest(errors);
    }

    /**
     * 查询参数、路径参数上的校验失败（比如分页的 page=0、size=1000）。Spring 默认也回 400，但没有 code 和 errors，
     * 这里改成和请求体校验失败一样的格式，前端只用认一种。
     */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = ex.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> fieldError(result.getMethodParameter().getParameterName(),
                                error.getDefaultMessage())))
                .toList();
        return invalidRequest(errors);
    }

    /**
     * 请求体读不出来：不是合法的 JSON、字段类型不对（"skuId":"abc"），或者整数字段传了小数（"skuId":1.5，
     * spring.jackson.deserialization.accept-float-as-int 关掉了，不会悄悄截成 1）。Spring 默认的 400 没有 code，
     * 这里补上 INVALID_REQUEST_BODY。不回显解析器的原话：里面会带上用户填的值。
     */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, ErrorCodes.INVALID_REQUEST_BODY,
                "请求体格式不对：不是合法的 JSON，或者字段的类型不对"));
    }

    private static Map<String, String> fieldError(String field, String message) {
        return Map.of("field", String.valueOf(field), "message", message == null ? "不合法" : message);
    }

    private static ResponseEntity<Object> invalidRequest(List<Map<String, String>> errors) {
        ProblemDetail body = problem(HttpStatus.BAD_REQUEST, ErrorCodes.INVALID_REQUEST, "请求参数不合法");
        body.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception e) {
        var match = DependencyFailures.classify(e);
        if (match.isPresent()) {
            log.warn("{}", DependencyFailures.describe(match.get(), e, DependencyFailures.requestOperation()));
            return handleBiz(BizException.serviceBusy());
        }
        log.error("未处理的异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodes.INTERNAL_ERROR, "服务器内部错误"));
    }

    @Override
    protected ResponseEntity<Object> handleAsyncRequestTimeoutException(AsyncRequestTimeoutException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        log.error("异步请求超时 {}", DependencyFailures.requestOperation());
        return ResponseEntity.status(status).header(HttpHeaders.RETRY_AFTER, "1")
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorCodes.ASYNC_TIMEOUT, "请求处理超时，请稍后重试"));
    }

    public static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        return body;
    }
}
