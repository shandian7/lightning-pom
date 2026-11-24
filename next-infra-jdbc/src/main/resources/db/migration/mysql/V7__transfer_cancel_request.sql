-- V7: a cancel instruction that has to survive the instance that received it.
--
-- A cluster runs several control planes and exactly one of them holds an agent's session. The operator's
-- DELETE can land on any of them, so the receiving one records the decision here and the instance driving
-- the transfer reads it while it waits for the next acknowledgement. That is the whole mechanism: no
-- instance registry, no inter-node port, and nothing claimed to the caller that this instance cannot do.
--
-- Empty means "nobody has asked", so the empty reason of an operator who gave none is spelled out by the
-- caller rather than stored as the absence of a decision. Terminal rows clear it: an instruction on a
-- finished transfer would be a claim that something is still being asked to stop.

ALTER TABLE file_transfer ADD COLUMN cancel_requested VARCHAR(512) NOT NULL DEFAULT '';
