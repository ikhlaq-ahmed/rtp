package com.example.rtp.reconciliation;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReconciliationController {

    private final ReconciliationService service;

    ReconciliationController(ReconciliationService service) {
        this.service = service;
    }

    /** Live reconciliation of one Inbound File; 404 if there is no such file. */
    @GetMapping("/files/{id}/reconciliation")
    ResponseEntity<Reconciliation> reconciliation(@PathVariable long id) {
        return ResponseEntity.of(service.reconcile(id));
    }

    /**
     * Reconciles one Inbound File now, as the scheduled job would: saves the snapshot, and opens or closes its
     * RECONCILIATION_BREAK case. Safe to repeat. 404 if there is no such file.
     */
    @PostMapping("/files/{id}/reconciliation")
    ResponseEntity<Reconciliation> reconcileNow(@PathVariable long id) {
        return ResponseEntity.of(service.refresh(id));
    }
}
