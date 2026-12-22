-- V158: a machine's refusal is its own outcome, not a timeout.
--
-- The cluster queue used to carry four failure kinds, none of which a refusal could use: the owner's
-- dispatcher let CommandRefusedException and AgentPolicyUnsupportedException escape, the task row never
-- reached a terminal state, and the origin (whose wait is shorter than the lease) recorded the answer as
-- COMMAND_TIMED_OUT. These two kinds let the owner write the machine's own answer down, and the origin maps
-- them back to the exceptions the local path already throws.

ALTER TABLE agent_session_task DROP CHECK ck_agent_session_task_failure;

ALTER TABLE agent_session_task
    ADD CONSTRAINT ck_agent_session_task_failure
        CHECK (failure_kind IS NULL OR failure_kind IN (
            'AGENT_UNREACHABLE', 'COMMAND_TIMED_OUT', 'RESULT_LOST', 'ERROR', 'REFUSED', 'POLICY_UNSUPPORTED'));
