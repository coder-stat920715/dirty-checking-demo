package com.example.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import com.example.demo.domain.Employee;
import com.example.demo.exception.BusinessCheckedException;
import com.example.demo.repository.AuditLogRepository;
import com.example.demo.repository.EmployeeRepository;
import com.example.demo.service.EmployeeService;
import net.ttddyy.dsproxy.QueryCount;
import net.ttddyy.dsproxy.QueryCountHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * NOTE: tests are deliberately NOT @Transactional - that would wrap every scenario in one big
 * transaction/persistence context and destroy exactly the behaviour being demonstrated.
 */
@SpringBootTest
class DirtyCheckingAndPropagationTest {

    private static final BigDecimal ORIGINAL = new BigDecimal("50000.00");

    @Autowired EmployeeService employeeService;
    @Autowired EmployeeRepository employeeRepository;
    @Autowired AuditLogRepository auditLogRepository;

    private Long id;

    @BeforeEach
    void resetDatabase() {
        auditLogRepository.deleteAllInBatch();
        employeeRepository.deleteAllInBatch();
        id = employeeRepository.saveAndFlush(new Employee(null, "Alice", "Engineering", ORIGINAL)).getId();
        QueryCountHolder.clear(); // measure only the scenario itself
    }

    // ---- helpers ----------------------------------------------------------------------

    /** Snapshot counts BEFORE any verification query runs. */
    private QueryCount counts() {
        return QueryCountHolder.getGrandTotal();
    }

    private void assertCounts(QueryCount c, long select, long insert, long update) {
        assertThat(c.getSelect()).as("SELECT count").isEqualTo(select);
        assertThat(c.getInsert()).as("INSERT count").isEqualTo(insert);
        assertThat(c.getUpdate()).as("UPDATE count").isEqualTo(update);
    }

    private Employee reload() {
        return employeeRepository.findById(id).orElseThrow();
    }

    // ---- Part A -----------------------------------------------------------------------

    @Test
    void s1_dirtyCheckingUpdatesWithoutSave() {
        employeeService.updateSalaryWithDirtyChecking(id, new BigDecimal("60000.00"));
        QueryCount c = counts();

        assertCounts(c, 1, 0, 1);
        assertThat(reload().getSalary()).isEqualByComparingTo("60000.00");
    }

    @Test
    void s2_redundantSaveOnManagedEntity() {
        employeeService.updateDepartmentWithRedundantSave(id, "Sales");
        QueryCount c = counts();

        assertCounts(c, 1, 0, 1);
        assertThat(reload().getDepartment()).isEqualTo("Sales");
    }

    @Test
    void s3_detachedSaveMergesWithExtraSelect() {
        employeeService.updateDepartmentWithoutTransactionalUsingSave(id, "Marketing");
        QueryCount c = counts();

        assertCounts(c, 2, 0, 1);
        assertThat(reload().getDepartment()).isEqualTo("Marketing");
    }

    @Test
    void s4_noTransactionNoSaveSilentlyLosesUpdate() {
        employeeService.updateSalaryWithoutTransactionalBroken(id, new BigDecimal("99999.00"));
        QueryCount c = counts();

        assertCounts(c, 1, 0, 0);
        assertThat(reload().getSalary()).isEqualByComparingTo(ORIGINAL);
    }

    @Test
    void s5_multipleSetsConsolidatedIntoOneUpdate() {
        employeeService.updateSalaryMultipleTimesInOneTx(id,
                new BigDecimal("51000.00"), new BigDecimal("52000.00"), new BigDecimal("53000.00"));
        QueryCount c = counts();

        assertCounts(c, 1, 0, 1);
        assertThat(reload().getSalary()).isEqualByComparingTo("53000.00");
    }

    @Test
    void s6_netZeroChangeSkipsUpdate() {
        employeeService.updateSalaryNetZeroChange(id, new BigDecimal("77777.00"));
        QueryCount c = counts();

        assertCounts(c, 1, 0, 0);
        assertThat(reload().getSalary()).isEqualByComparingTo(ORIGINAL);
    }

    @Test
    void s7_readOnlyTransactionSkipsDirtyChecking() {
        employeeService.updateInsideReadOnlyTransaction(id, new BigDecimal("88888.00"));
        QueryCount c = counts();

        assertCounts(c, 1, 0, 0);
        assertThat(reload().getSalary()).isEqualByComparingTo(ORIGINAL);
    }

    // ---- Part B -----------------------------------------------------------------------

    @Test
    void s8_saveAndFlushThenRuntimeExceptionRollsBackFlushedRow() {
        assertThatThrownBy(() -> employeeService.saveAndFlushThenThrowRuntimeException(id, new BigDecimal("70000.00")))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Simulated failure");
        QueryCount c = counts();

        assertCounts(c, 1, 0, 1); // UPDATE was sent over JDBC...
        assertThat(reload().getSalary()).isEqualByComparingTo(ORIGINAL); // ...but rolled back
    }

    @Test
    void s9_selfInvocationBypassesProxyAndDoesNotRollBack() {
        assertThatThrownBy(() -> employeeService.selfInvocationBypassDemo(id, new BigDecimal("70000.00")))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Simulated failure");
        QueryCount c = counts();

        assertCounts(c, 2, 0, 1); // findById + merge-reload SELECTs, one UPDATE
        assertThat(reload().getSalary()).isEqualByComparingTo("70000.00"); // NOT rolled back
        assertThat(auditLogRepository.count()).isZero();
    }

    @Test
    void s10a_requiredRollsBackEmployeeAndAuditLog() {
        assertThatThrownBy(() -> employeeService.propagationRequiredVsRequiresNew(id, new BigDecimal("65000.00"), false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Simulated failure");
        QueryCount c = counts();

        assertCounts(c, 1, 1, 0); // audit INSERT executed (IDENTITY), then rolled back; no flush of employee
        assertThat(reload().getSalary()).isEqualByComparingTo(ORIGINAL);
        assertThat(auditLogRepository.count()).isZero();
    }

    @Test
    void s10b_requiresNewCommitsAuditLogIndependently() {
        assertThatThrownBy(() -> employeeService.propagationRequiredVsRequiresNew(id, new BigDecimal("65000.00"), true))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Simulated failure");
        QueryCount c = counts();

        assertCounts(c, 1, 1, 0);
        assertThat(reload().getSalary()).isEqualByComparingTo(ORIGINAL);
        assertThat(auditLogRepository.findAll()).hasSize(1);
        assertThat(auditLogRepository.findAll().get(0).getAction()).contains("employee " + id);
        assertThat(auditLogRepository.findAll().get(0).getCreatedAt()).isNotNull();
    }

    @Test
    void s11a_checkedExceptionCommitsByDefault() {
        assertThatThrownBy(() -> employeeService.checkedExceptionRollbackDemo(id, new BigDecimal("61000.00"), false))
                .isInstanceOf(BusinessCheckedException.class);
        QueryCount c = counts();

        assertCounts(c, 1, 0, 1);
        assertThat(reload().getSalary()).isEqualByComparingTo("61000.00"); // committed despite exception
    }

    @Test
    void s11b_checkedExceptionRollsBackWithRollbackFor() {
        assertThatThrownBy(() -> employeeService.checkedExceptionRollbackDemo(id, new BigDecimal("61000.00"), true))
                .isInstanceOf(BusinessCheckedException.class);
        QueryCount c = counts();

        assertCounts(c, 1, 0, 0); // rollback happens before the commit-time flush
        assertThat(reload().getSalary()).isEqualByComparingTo(ORIGINAL);
    }
}
