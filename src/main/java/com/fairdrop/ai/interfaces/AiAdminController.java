package com.fairdrop.ai.interfaces;

import com.fairdrop.ai.application.AiCallQueryService;
import com.fairdrop.ai.domain.*;
import com.fairdrop.common.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.validation.constraints.*;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.OffsetDateTime;

@RestController
@RequestMapping("/api/admin/ai")
public class AiAdminController {
    private final AiCallQueryService query;

    private final ObjectMapper json;

    public AiAdminController(AiCallQueryService query, ObjectMapper json) {
        this.query = query;
        this.json = json;
    }

    @GetMapping("/features")
    public AiAdminResponse.Features features() {
        return AiAdminResponse.features(query.features());
    }

    @GetMapping("/calls")
    public PageResult<AiAdminResponse.Call> calls(
            @RequestParam(required = false) LlmFeature feature,
            @RequestParam(required = false) LlmStatus status,
            @RequestParam(required = false) String refType,
            @RequestParam(required = false) String refKey,
            @RequestParam(required = false) String evalRunId,
            @RequestParam(required = false) String promptId,
            @RequestParam(required = false) OffsetDateTime from,
            @RequestParam(required = false) OffsetDateTime to,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        var filter =
                new AiCallQueryService.CallQuery(
                        feature,
                        status,
                        refType,
                        refKey,
                        evalRunId,
                        promptId,
                        AiAdminResponse.local(from),
                        AiAdminResponse.local(to),
                        page,
                        size);
        return AiAdminResponse.page(query.page(filter));
    }

    @GetMapping("/calls/{id}")
    public AiAdminResponse.Detail detail(@PathVariable long id) {
        return AiAdminResponse.detail(query.detail(id), json);
    }

    @GetMapping("/summary")
    public AiAdminResponse.Summary summary(
            @RequestParam(required = false) LlmFeature feature,
            @RequestParam OffsetDateTime from,
            @RequestParam OffsetDateTime to) {
        return AiAdminResponse.summary(
                query.summary(feature, AiAdminResponse.local(from), AiAdminResponse.local(to)));
    }

    @ExceptionHandler({
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class
    })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    ProblemDetail invalidParameter() {
        return GlobalExceptionHandler.problem(
                HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请求参数缺失或格式不对");
    }
}
