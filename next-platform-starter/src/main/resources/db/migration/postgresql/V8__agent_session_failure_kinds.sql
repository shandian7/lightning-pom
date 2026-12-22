-- V8: a machine's refusal is its own outcome, not a timeout (the SQLite/MySQL V158 slice).

ALTER TABLE agent_session_task DROP CONSTRAINT ck_agent_session_task_failure;

ALTER TABLE agent_session_task
    ADD CONSTRAINT ck_agent_session_task_failure
        CHECK (failure_kind IS NULL OR failure_kind IN (
            'AGENT_UNREACHABLE', 'COMMAND_TIMED_OUT', 'RESULT_LOST', 'ERROR', 'REFUSED', 'POLICY_UNSUPPORTED'));
