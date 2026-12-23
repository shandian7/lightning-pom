-- V139: align the audit vocabulary with the specification's verb names.
--
-- The old names stay in audit_action because they describe rows already written; only new events use the
-- spec names. PipelineChainReconciler now records pipeline.chain.fire, and pause/resume record
-- pipeline.run.pause / pipeline.run.resume.

INSERT INTO audit_action (code) VALUES ('pipeline.chain.fire');
INSERT INTO audit_action (code) VALUES ('pipeline.run.pause');
INSERT INTO audit_action (code) VALUES ('pipeline.run.resume');
