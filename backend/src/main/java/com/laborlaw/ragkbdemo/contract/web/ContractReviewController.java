package com.laborlaw.ragkbdemo.contract.web;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.Failure;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewPipeline;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.ByteBuffer;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.BODY_TOO_LARGE;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.DISABLED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.INTERNAL_ERROR;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.INVALID_REQUEST;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.SERVICE_UNAVAILABLE;
import static java.nio.charset.StandardCharsets.UTF_8;

@RestController
public class ContractReviewController {
    private final ContractReviewProperties properties;
    private final ObjectProvider<ContractReviewPipeline> pipelines;
    private final ObjectReader reader;

    public ContractReviewController(ContractReviewProperties properties, ObjectProvider<ContractReviewPipeline> pipelines,
                                    ObjectMapper mapper) {
        this.properties = properties;
        this.pipelines = pipelines;
        this.reader = mapper.readerFor(ContractReviewRequest.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    // Keep both content negotiation and body binding from rejecting input before the disabled check.
    @PostMapping("/api/contracts/review")
    public ResponseEntity<ApiResponse<ContractReviewReport>> review(HttpServletRequest http) {
        if (!properties.isEnabled()) throw DISABLED.failure();
        try {
            ContractReviewRequest request = readRequest(http);
            request.checkTextLimit(properties.getMaxTextCodePoints());
            ContractReviewPipeline pipeline = pipelines.getIfAvailable();
            if (pipeline == null) throw SERVICE_UNAVAILABLE.failure();
            ContractReviewReport report = pipeline.review(request);
            if (report == null) throw SERVICE_UNAVAILABLE.failure();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
                    .body(ApiResponse.success(report));
        } catch (Failure failure) {
            // MVC can log resolved exceptions. Only allow a fresh, fixed message across that boundary.
            throw failure.code().failure();
        } catch (RuntimeException ignored) {
            throw INTERNAL_ERROR.failure();
        }
    }

    private ContractReviewRequest readRequest(HttpServletRequest http) {
        try {
            int limit = properties.getMaxBodyBytes();
            byte[] bytes = http.getInputStream().readNBytes(limit + 1);
            if (bytes.length > limit) throw BODY_TOO_LARGE.failure();

            MediaType type = MediaType.parseMediaType(http.getContentType());
            if (!MediaType.APPLICATION_JSON.equalsTypeAndSubtype(type)
                    || (type.getCharset() != null && !UTF_8.equals(type.getCharset()))
                    || http.getQueryString() != null) {
                throw INVALID_REQUEST.failure();
            }
            // Decode strictly before binding. Jackson's byte input also auto-detects UTF-16 and UTF-32.
            String json = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            ContractReviewRequest request = reader.readValue(json);
            if (request == null || !UTF_8.newEncoder().canEncode(request.text())
                    || !UTF_8.newEncoder().canEncode(request.clientRequestId())) {
                throw INVALID_REQUEST.failure();
            }
            return request;
        } catch (IOException | IllegalArgumentException ignored) {
            throw INVALID_REQUEST.failure();
        }
    }
}
