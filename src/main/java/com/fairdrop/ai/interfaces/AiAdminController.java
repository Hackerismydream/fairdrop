package com.fairdrop.ai.interfaces;

import com.fairdrop.ai.application.AiCallQueryService;
import com.fairdrop.ai.domain.*;
import com.fairdrop.common.*;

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

    public AiAdminController(AiCallQueryService query) {
        this.query = query;
    }

    @GetMapping("/features")
    public AiCallQueryService.Features features() {
        return query.features();
    }

    @GetMapping("/calls")
    public PageResult<AiCallQueryService.Call> calls(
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
        if (from != null && to != null && !from.isBefore(to))
            throw BizException.badRequest("INVALID_REQUEST", "时间范围无效");
        return query.page(
                new AiCallRepository.Filter(
                        feature,
                        status,
                        refType,
                        refKey,
                        evalRunId,
                        promptId,
                        AiCallQueryService.local(from),
                        AiCallQueryService.local(to)),
                page,
                size);
    }

    @GetMapping("/calls/{id}")
    public AiCallQueryService.Detail detail(@PathVariable long id) {
        return query.detail(id);
    }

    @GetMapping("/summary")
    public AiCallQueryService.Summary summary(
            @RequestParam(required = false) LlmFeature feature,
            @RequestParam OffsetDateTime from,
            @RequestParam OffsetDateTime to) {
        return query.summary(feature, from, to);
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
