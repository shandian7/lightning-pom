-- V146: a refusal by the machine is a failure reason of its own.
--
-- The command channel maps a refused command to FAILED with `failure_reason = POLICY_REFUSED:<code>`, and to
-- AGENT_POLICY_UNSUPPORTED when the machine never advertised exec.policy. The CHECK on the row still only
-- allowed the four transport reasons, so a real refusal would have failed the UPDATE and left the run
-- hanging in RUNNING. See the SQLite half for the rebuild; MySQL alters the column and the constraint here.

ALTER TABLE command_run MODIFY COLUMN failure_reason VARCHAR(64) NULL;

ALTER TABLE command_run DROP CONSTRAINT ck_command_run_failure;

ALTER TABLE command_run ADD CONSTRAINT ck_command_run_failure CHECK (
    (status = 'FAILED' AND (
        failure_reason IN ('EXIT_CODE', 'RESULT_LOST', 'AGENT_UNREACHABLE', 'ERROR', 'AGENT_POLICY_UNSUPPORTED')
        OR failure_reason LIKE 'POLICY\\_REFUSED:%'
    ))
    OR (status <> 'FAILED' AND failure_reason IS NULL)
);
