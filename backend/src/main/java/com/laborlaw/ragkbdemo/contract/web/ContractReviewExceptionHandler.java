package com.laborlaw.ragkbdemo.contract.web;

import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.ErrorData;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.Failure;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = ContractReviewController.class)
public class ContractReviewExceptionHandler {
    @ExceptionHandler(Failure.class)
    public ResponseEntity<ApiResponse<ErrorData>> handleFailure(Failure failure) {
        return error(failure.code());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<ErrorData>> handleUnexpected() {
        return error(ContractReviewErrorCode.INTERNAL_ERROR);
    }

    private ResponseEntity<ApiResponse<ErrorData>> error(ContractReviewErrorCode code) {
        return ResponseEntity.status(code.httpStatus()).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(code.httpStatus().value(), code.message(), new ErrorData(code)));
    }
}
