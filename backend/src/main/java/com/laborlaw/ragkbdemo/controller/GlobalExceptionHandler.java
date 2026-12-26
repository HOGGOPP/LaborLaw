package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.exception.AdminAuthException;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.exception.EsOperationException;
import com.laborlaw.ragkbdemo.exception.QaAskException;
import com.laborlaw.ragkbdemo.vo.QaAskResultVO;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionJobView;
import com.laborlaw.ragkbdemo.ingestion.LegacyKnowledgeIngestionException;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getDefaultMessage() == null ? "请求参数校验失败" : error.getDefaultMessage())
                .orElse("请求参数校验失败");
        return ApiResponse.error(400, message, null);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleHttpMessageNotReadable(HttpMessageNotReadableException ex) {
        return ApiResponse.error(400, "请求体格式不正确", null);
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleRequestParameterError(Exception ex) {
        return ApiResponse.error(400, "请求参数格式不正确", null);
    }

    @ExceptionHandler(QaAskException.class)
    public ResponseEntity<ApiResponse<QaAskResultVO>> handleQaAsk(QaAskException ex) {
        return ResponseEntity.status(ex.getStatusCode())
                .body(ApiResponse.error(ex.getStatusCode(), QaAskController.failureMessage(ex.getResult()),
                        QaAskController.toVo(ex.getResult())));
    }

    @ExceptionHandler(AdminAuthException.class)
    public ResponseEntity<ApiResponse<Void>> handleAdminAuth(AdminAuthException ex) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode());
        return ResponseEntity.status(status)
                .body(ApiResponse.error(ex.getStatusCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(EsOperationException.class)
    public ResponseEntity<ApiResponse<Void>> handleEsOperation(EsOperationException ex) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode());
        return ResponseEntity.status(status)
                .body(ApiResponse.error(ex.getStatusCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(ApiOperationException.class)
    public ResponseEntity<ApiResponse<Void>> handleApiOperation(ApiOperationException ex) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode());
        return ResponseEntity.status(status)
                .body(ApiResponse.error(ex.getStatusCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(LegacyKnowledgeIngestionException.class)
    public ResponseEntity<ApiResponse<LegacyIngestionJobView>> handleLegacyIngestion(
            LegacyKnowledgeIngestionException ex) {
        return ResponseEntity.status(ex.getStatusCode())
                .body(ApiResponse.error(
                        ex.getStatusCode(),
                        ex.getMessage(),
                        ex.getJob()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(404, "Not found", null));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataAccess(DataAccessException ex) {
        LOGGER.error("Database request failed", ex);
        return internalServerError();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        LOGGER.error("Unhandled request failure", ex);
        return internalServerError();
    }

    private ResponseEntity<ApiResponse<Void>> internalServerError() {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, "服务内部错误", null));
    }
}
