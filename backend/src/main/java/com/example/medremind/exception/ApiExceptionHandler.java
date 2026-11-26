package com.example.medremind.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import java.util.*;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    public record ErrorResponse(String code, String message, String traceId, Map<String, String> details) { }

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ErrorResponse> business(BusinessException e, HttpServletRequest r) {
        return response(e.getStatus(), e.getCode(), e.getMessage(), r, Map.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> validation(MethodArgumentNotValidException e, HttpServletRequest r) {
        Map<String,String> details = new HashMap<>(); for (FieldError f : e.getBindingResult().getFieldErrors()) details.put(f.getField(), f.getDefaultMessage());
        return response(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请求参数不合法", r, details);
    }

    /** 请求体不是合法 JSON 或字段类型不匹配：属于客户端错误，不能归类为系统故障。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> unreadable(HttpMessageNotReadableException e, HttpServletRequest r) {
        log.warn("请求体解析失败 traceId={} uri={} 原因={}", traceId(r), r.getRequestURI(), e.getMostSpecificCause().getMessage());
        return response(HttpStatus.BAD_REQUEST, "INVALID_BODY", "请求体格式不正确", r, Map.of());
    }

    /**
     * 路径不存在。必须返回 404：前端约定「404/405/501 表示接口尚未实现」，
     * 并据此切换到演示数据；若返回 500 会让前端无法降级。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ErrorResponse> notFound(NoResourceFoundException e, HttpServletRequest r) {
        return response(HttpStatus.NOT_FOUND, "NOT_FOUND", "请求的接口不存在", r, Map.of());
    }

    /** 方法不允许，同样需要如实返回 405 而不是 500。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorResponse> methodNotAllowed(HttpRequestMethodNotSupportedException e, HttpServletRequest r) {
        return response(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "请求方法不被支持", r, Map.of());
    }

    /** Content-Type 不被支持：属于客户端错误，返回 415。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorResponse> mediaTypeNotSupported(HttpMediaTypeNotSupportedException e, HttpServletRequest r) {
        return response(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "请求内容类型不被支持", r, Map.of());
    }

    /**
     * 上传文件超过 multipart 上限。
     *
     * 这个异常是容器在进入业务代码之前抛的，所以拿不到 AvatarStorageService 里那句
     * 更具体的提示；但用户看到的必须是"图片太大"而不是笼统的 500——
     * 后者会让人以为是服务器坏了，实际只要换张小一点的图就能成功。
     * 413 也是这个场景的标准状态码。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorResponse> uploadTooLarge(MaxUploadSizeExceededException e, HttpServletRequest r) {
        return response(HttpStatus.PAYLOAD_TOO_LARGE, "AVATAR_TOO_LARGE", "图片不能超过 8MB", r, Map.of());
    }

    /**
     * 唯一约束等数据冲突。例如两个请求并发注册同一用户名时，
     * 先做过存在性校验也可能同时通过，最终由数据库唯一键拦截，
     * 这种情况属于业务冲突，必须返回 409 而不是 500。
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ErrorResponse> conflict(DataIntegrityViolationException e, HttpServletRequest r) {
        log.warn("数据冲突 traceId={} uri={} 原因={}", traceId(r), r.getRequestURI(), e.getMostSpecificCause().getMessage());
        return response(HttpStatus.CONFLICT, "DATA_CONFLICT", "数据已存在或与现有记录冲突", r, Map.of());
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ErrorResponse> denied(AccessDeniedException e, HttpServletRequest r) {
        return response(HttpStatus.FORBIDDEN, "FORBIDDEN", "无权执行此操作", r, Map.of());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> unknown(Exception e, HttpServletRequest r) {
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "系统暂时无法处理请求", r, Map.of(), e);
    }

    private ResponseEntity<ErrorResponse> response(HttpStatus s, String c, String m, HttpServletRequest r, Map<String,String> d) {
        return response(s, c, m, r, d, null);
    }

    private ResponseEntity<ErrorResponse> response(HttpStatus s, String c, String m, HttpServletRequest r, Map<String,String> d, Exception cause) {
        String traceId = traceId(r);
        // 兜底异常必须落日志，否则线上只返回 traceId 却无处可查。
        if (cause != null) log.error("未处理异常 traceId={} method={} uri={}", traceId, r.getMethod(), r.getRequestURI(), cause);
        return ResponseEntity.status(s).body(new ErrorResponse(c, m, traceId, d));
    }

    private String traceId(HttpServletRequest r) {
        return Optional.ofNullable(r.getHeader("X-Request-Id")).orElse(UUID.randomUUID().toString());
    }
}
