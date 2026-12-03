package com.example.demo.service;

import java.math.BigDecimal;

import com.example.demo.domain.Employee;
import com.example.demo.exception.BusinessCheckedException;
import com.example.demo.repository.EmployeeRepository;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final AuditLogService auditLogService;
    /** Proxy of this very bean - only used where two differently-annotated methods must be reached via the proxy. */
    private final EmployeeService self;

    public EmployeeService(EmployeeRepository employeeRepository,
                           AuditLogService auditLogService,
                           @Lazy EmployeeService self) {
        this.employeeRepository = employeeRepository;
        this.auditLogService = auditLogService;
        this.self = self;
    }

    // =====================================================================================
    // Part A: Dirty checking & entity lifecycle states
    // =====================================================================================

    /**
     * 1. Pure dirty checking. findById() loads the entity into the StatefulPersistenceContext and
     * stores a loadedState snapshot (copy of every property value). At pre-commit flush Hibernate
     * compares currentState to loadedState, finds salary changed and emits the UPDATE.
     * Expected: 1 SELECT + 1 UPDATE. No save() needed.
     */
    @Transactional
    public void updateSalaryWithDirtyChecking(Long id, BigDecimal newSalary) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary);
    }

    /**
     * 2. Redundant save(). The entity is already MANAGED, so SimpleJpaRepository.save() ->
     * em.merge(emp) just returns the same instance (no reload, no copy). The UPDATE still comes
     * from dirty checking at flush.
     * Expected: 1 SELECT + 1 UPDATE.
     */
    @Transactional
    public void updateDepartmentWithRedundantSave(Long id, String newDept) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setDepartment(newDept);
        employeeRepository.save(emp); // redundant: merge() on a managed entity is a no-op
    }

    /**
     * 3. No service-level transaction. findById() runs in its own (read-only) transaction; when it
     * returns, the persistence context closes and emp is DETACHED. save() sees a non-null id, so
     * calls merge(): in a NEW transaction Hibernate SELECTs a managed copy, copies the detached
     * state onto it, and flushes the UPDATE.
     * Expected: 2 SELECTs + 1 UPDATE.
     */
    public void updateDepartmentWithoutTransactionalUsingSave(Long id, String newDept) {
        Employee emp = employeeRepository.findById(id).orElseThrow(); // tx #1, emp detached afterwards
        emp.setDepartment(newDept);
        employeeRepository.save(emp);                                 // tx #2: merge() -> SELECT + UPDATE
    }

    /**
     * 4. Silent failure. emp is DETACHED as soon as findById() returns, so no persistence context
     * tracks it (its loadedState went away with the closed session). Nobody ever flushes.
     * Expected: 1 SELECT + 0 UPDATE. Database unchanged.
     */
    public void updateSalaryWithoutTransactionalBroken(Long id, BigDecimal newSalary) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary); // lost
    }

    /**
     * 5. Several mutations, one flush. Dirty checking compares only the FINAL state with the
     * snapshot, so intermediate values s1 and s2 never reach the database.
     * Expected: 1 SELECT + 1 UPDATE (salary = s3).
     */
    @Transactional
    public void updateSalaryMultipleTimesInOneTx(Long id, BigDecimal s1, BigDecimal s2, BigDecimal s3) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(s1);
        emp.setSalary(s2);
        emp.setSalary(s3);
    }

    /**
     * 6. Net-zero change. The entity is "touched" but its final state equals loadedState, so the
     * entity is not dirty and Hibernate skips the UPDATE.
     * Expected: 1 SELECT + 0 UPDATE.
     */
    @Transactional
    public void updateSalaryNetZeroChange(Long id, BigDecimal tempSalary) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        BigDecimal original = emp.getSalary();
        emp.setSalary(tempSalary);
        emp.setSalary(original); // back to the snapshot value
    }

    /**
     * 7. Read-only transaction. Spring sets the Hibernate session to FlushMode.MANUAL (and
     * default-read-only), so entities are loaded without a dirty-checking snapshot and the
     * commit-time flush never happens.
     * Expected: 1 SELECT + 0 UPDATE.
     */
    @Transactional(readOnly = true)
    public void updateInsideReadOnlyTransaction(Long id, BigDecimal newSalary) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary); // ignored
    }

    // =====================================================================================
    // Part B: saveAndFlush(), rollback & propagation
    // =====================================================================================

    /**
     * 8. flush() sends the UPDATE over JDBC right away but does NOT commit. The RuntimeException
     * then makes Spring roll the transaction back, undoing the flushed row.
     * Expected: 1 SELECT + 1 UPDATE executed; DB value unchanged.
     */
    @Transactional
    public void saveAndFlushThenThrowRuntimeException(Long id, BigDecimal newSalary) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary);
        employeeRepository.saveAndFlush(emp);
        throw new RuntimeException("Simulated failure");
    }

    /**
     * 9. Self-invocation. This method is called through the proxy but is not transactional; the
     * call to this.internal...() is a plain Java call that bypasses the proxy, so the
     * inner @Transactional is IGNORED. findById() -> detached emp; saveAndFlush() -> merge in its
     * own repository transaction (extra SELECT + UPDATE) that COMMITS on return. The later
     * RuntimeException has nothing left to roll back.
     * Expected: 2 SELECTs + 1 UPDATE; DB value CHANGED.
     */
    public void selfInvocationBypassDemo(Long id, BigDecimal newSalary) {
        this.internalSaveAndFlushAndFail(id, newSalary); // bypasses the proxy!
    }

    @Transactional
    public void internalSaveAndFlushAndFail(Long id, BigDecimal newSalary) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary);
        employeeRepository.saveAndFlush(emp);
        throw new RuntimeException("Simulated failure");
    }

    /**
     * 10. Propagation. Outer tx: load employee, dirty it, write an audit row via another bean,
     * then fail.
     *  - REQUIRED:      audit INSERT joins the outer tx -> both rolled back (audit table empty).
     *  - REQUIRES_NEW:  outer tx suspended, audit INSERT commits independently -> audit row survives.
     * Either way the salary is NOT updated: the rollback happens before any flush, so the dirty
     * employee is never even written (1 SELECT, 1 INSERT, 0 UPDATE).
     */
    @Transactional
    public void propagationRequiredVsRequiresNew(Long id, BigDecimal newSalary, boolean useRequiresNew) {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary);

        if (useRequiresNew) {
            auditLogService.logRequiresNew("Salary change attempted for employee " + id);
        } else {
            auditLogService.logRequired("Salary change attempted for employee " + id);
        }
        throw new RuntimeException("Simulated failure");
    }

    /**
     * 11. Checked exceptions. Spring rolls back only on RuntimeException/Error by default.
     * This method is intentionally NOT @Transactional; it delegates through the proxy ('self')
     * to one of two variants:
     *  - default @Transactional:               checked exception -> COMMIT (1 SELECT + 1 UPDATE)
     *  - @Transactional(rollbackFor=Exception) checked exception -> ROLLBACK (1 SELECT + 0 UPDATE)
     */
    public void checkedExceptionRollbackDemo(Long id, BigDecimal newSalary, boolean withRollbackFor)
            throws BusinessCheckedException {
        if (withRollbackFor) {
            self.updateThenThrowCheckedWithRollbackFor(id, newSalary);
        } else {
            self.updateThenThrowCheckedDefault(id, newSalary);
        }
    }

    @Transactional
    public void updateThenThrowCheckedDefault(Long id, BigDecimal newSalary) throws BusinessCheckedException {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary);
        throw new BusinessCheckedException("Checked failure (default rollback rules)");
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateThenThrowCheckedWithRollbackFor(Long id, BigDecimal newSalary) throws BusinessCheckedException {
        Employee emp = employeeRepository.findById(id).orElseThrow();
        emp.setSalary(newSalary);
        throw new BusinessCheckedException("Checked failure (rollbackFor = Exception.class)");
    }
}
