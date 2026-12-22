-- V6: seed the metric cleanup lease row on PostgreSQL.
--
-- MySQL and SQLite seed this row in their V90, where the table and its one row ship together. The
-- PostgreSQL baseline predates the table's seed row being noticed missing, and editing V1 would change its
-- checksum for every installed deployment - Flyway refuses to start on that. So the row arrives here
-- instead. ON CONFLICT keeps the statement safe on a database that already has it.
--
-- Without this row the conditional claim in JdbcMetricHistoryStore never matches anything, so no
-- installation's raw samples or rollups are ever pruned.

INSERT INTO agent_metric_cleanup (id) VALUES ('metrics') ON CONFLICT (id) DO NOTHING;
