package com.example.demo.service;

import java.time.LocalDateTime;

import com.example.demo.domain.AuditLog;
import com.example.demo.repository.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Separate Spring bean, so calls from EmployeeService go through the AOP proxy and the
 * propagation settings below are actually honoured.
 */
@Service
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;

    public AuditLogService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    /**
     * REQUIRED: joins the caller's transaction (same connection, same persistence context).
     * The row is only committed if the outer transaction commits.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void logRequired(String action) {
        auditLogRepository.save(new AuditLog(null, action, LocalDateTime.now()));
    }

    /**
     * REQUIRES_NEW: suspends the caller's transaction, opens a new one on a new connection and
     * commits on method exit - independent of whatever happens to the outer transaction later.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logRequiresNew(String action) {
        auditLogRepository.save(new AuditLog(null, action, LocalDateTime.now()));
    }
}
