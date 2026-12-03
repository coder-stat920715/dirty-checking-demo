# JPA Dirty Checking & `@Transactional` Behavior Demo

Spring Boot 4.2.0 · Java 21 · Maven · H2 · Lombok · datasource-proxy (`QueryCountHolder`)

```bash
mvn test        # runs DirtyCheckingAndPropagationTest (asserts DB state + exact SQL counts)
```

All statement counts are measured per scenario by wrapping the `DataSource` in datasource-proxy
(`QueryCountConfig`). Tests are intentionally **not** `@Transactional`; `open-in-view` is off.

## Summary matrix

Initial row: `Alice / Engineering / 50000.00`.

| # | Scenario | Entity state | Persistence context behavior | SELECT | INSERT | UPDATE | Outcome |
|---|----------|--------------|------------------------------|:-:|:-:|:-:|---------|
| 1 | `@Transactional`, setter, no `save()` | Managed | `loadedState` snapshot vs current state at pre-commit flush -> dirty | 1 | 0 | 1 | Commit, persisted |
| 2 | `@Transactional`, setter + redundant `save()` | Managed | `save()` -> `merge()` on managed entity returns same instance (no-op) | 1 | 0 | 1 | Commit, persisted |
| 3 | No tx, setter + `save()` | **Detached** -> merged | `findById` tx closes; `merge()` in new tx reloads managed copy, copies state, flushes | 2 | 0 | 1 | Commit, persisted |
| 4 | No tx, setter, no `save()` | **Detached** | Session closed, snapshot gone, nobody flushes | 1 | 0 | 0 | Silent loss, **not** persisted |
| 5 | `@Transactional`, 3 setters | Managed | Only final state compared; intermediates never hit DB | 1 | 0 | 1 | Commit, final value `s3` |
| 6 | `@Transactional`, set temp then restore | Managed | Final state equals snapshot -> not dirty | 1 | 0 | 0 | Commit, no change |
| 7 | `@Transactional(readOnly = true)`, setter | Managed (read-only) | `FlushMode.MANUAL`, no snapshot; no flush at commit | 1 | 0 | 0 | Not persisted |
| 8 | `saveAndFlush` then `RuntimeException` | Managed | `flush()` sends UPDATE over JDBC, uncommitted | 1 | 0 | 1 | **Rollback**, not persisted |
| 9 | Self-invocation (`this.inner()`) | **Detached** -> merged | Proxy bypassed, inner `@Transactional` ignored; repository tx auto-commits | 2 | 0 | 1 | **No rollback**, persisted |
| 10a | Outer tx + `REQUIRED` audit, then throw | Managed | Audit joins outer tx; rollback occurs before any flush | 1 | 1 | 0 | Both rolled back (0 audit rows) |
| 10b | Outer tx + `REQUIRES_NEW` audit, then throw | Managed | Outer tx suspended; audit commits in its own tx | 1 | 1 | 0 | Employee rolled back, **audit row kept** |
| 11a | Checked exception, default `@Transactional` | Managed | Spring commits on checked exceptions -> flush runs | 1 | 0 | 1 | **Commit**, persisted |
| 11b | Checked exception, `rollbackFor = Exception.class` | Managed | Rollback before flush | 1 | 0 | 0 | **Rollback**, not persisted |

## Notes

- **Scenario 8 vs 10:** in 8 the UPDATE is sent (explicit flush) then rolled back. In 10 the salary is only dirty, never flushed, so Hibernate never emits an UPDATE at all.
- **`AuditLog` id uses `IDENTITY`**: a sequence would add `select next value for ...` statements (counted as SELECTs) and defer the INSERT to flush.
- **Scenario 11 uses a lazy self-reference** so both annotated variants are called through the Spring proxy (otherwise the demo would itself suffer from scenario 9).
