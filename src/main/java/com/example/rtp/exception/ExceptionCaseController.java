package com.example.rtp.exception;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ExceptionCaseController {

    static final int MAX_LIMIT = 1000;

    private final ExceptionCases cases;

    ExceptionCaseController(ExceptionCases cases) {
        this.cases = cases;
    }

    /** {@code GET /exceptions?type=TIMED_OUT&status=OPEN&limit=100}: newest first; OPEN, CLOSED or ALL; OPEN by default. */
    @GetMapping("/exceptions")
    List<ExceptionCase> list(@RequestParam(required = false) ExceptionCaseType type,
                             @RequestParam(defaultValue = "OPEN") ExceptionCases.Filter status,
                             @RequestParam(defaultValue = "100") int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }
        return cases.list(type, status, limit);
    }

    @GetMapping("/exceptions/{id}")
    ResponseEntity<ExceptionCase> one(@PathVariable long id) {
        return ResponseEntity.of(cases.find(id));
    }

    record CloseRequest(String resolution) {
    }

    /** Closes a case by hand; the resolution is required. 404 unknown, 409 already closed. */
    @PostMapping("/exceptions/{id}/close")
    ResponseEntity<ExceptionCase> close(@PathVariable long id, @RequestBody CloseRequest request) {
        if (request == null || request.resolution() == null || request.resolution().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "resolution is required");
        }
        return switch (cases.close(id, request.resolution())) {
            case NOT_FOUND -> ResponseEntity.notFound().build();
            case ALREADY_CLOSED -> ResponseEntity.status(HttpStatus.CONFLICT).body(cases.find(id).orElseThrow());
            case CLOSED -> ResponseEntity.ok(cases.find(id).orElseThrow());
        };
    }
}
