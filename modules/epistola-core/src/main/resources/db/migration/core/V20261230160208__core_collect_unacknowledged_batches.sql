-- What a consumer node was given by collect and has not acknowledged (#1610), one array element per
-- batch: the partitions it was read from and its highest sequence. An acknowledgement only names a
-- sequence, and may only cover what the node was given.
--
-- rollback-compatible: true
-- reason: Three nullable columns and a table the previous release neither reads nor writes.

ALTER TABLE consumer_node_assignments
    ADD COLUMN unacknowledged_partitions BIGINT[],
    ADD COLUMN unacknowledged_up_to      BIGINT[],
    ADD COLUMN forgotten_up_to           BIGINT;

-- The previous release kept no record of what it gave a node, and some of it may still be acknowledged.
-- So up to here it is not known, for every tenant there is.
CREATE TABLE collect_history_starts (
    tenant_key TENANT_KEY PRIMARY KEY REFERENCES tenants (id) ON DELETE CASCADE,
    after_sequence BIGINT NOT NULL
);

INSERT INTO collect_history_starts (tenant_key, after_sequence)
SELECT t.id, s.last_value FROM tenants t CROSS JOIN generation_results_sequence_seq s;

COMMENT ON TABLE collect_history_starts IS 'Tenants from before collect remembered what it gave a node (#1610). A tenant without a row has a complete history.';
COMMENT ON COLUMN collect_history_starts.after_sequence IS 'Results up to this sequence may have been given without a record of it.';
COMMENT ON COLUMN consumer_node_assignments.unacknowledged_partitions IS 'Per batch given to this node and not acknowledged in full: its partitions not acknowledged yet, one bit each (bit n is partition n). NULL before the first batch.';
COMMENT ON COLUMN consumer_node_assignments.unacknowledged_up_to IS 'Per batch in unacknowledged_partitions: its highest sequence.';
COMMENT ON COLUMN consumer_node_assignments.forgotten_up_to IS 'Highest sequence of the batches no longer remembered; an acknowledgement up to here covers only its own partition. NULL before the first batch.';
