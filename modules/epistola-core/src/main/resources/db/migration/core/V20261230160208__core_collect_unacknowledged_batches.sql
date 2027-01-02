-- What a consumer node was given by collect and has not acknowledged (#1610), one array element per
-- batch: the partitions it was read from and its highest sequence. An acknowledgement only names a
-- sequence, and may only cover what the node was given.
--
-- rollback-compatible: true
-- reason: Three nullable columns the previous release neither reads nor writes.

ALTER TABLE consumer_node_assignments
    ADD COLUMN unacknowledged_partitions BIGINT[],
    ADD COLUMN unacknowledged_up_to      BIGINT[],
    ADD COLUMN forgotten_up_to           BIGINT;

COMMENT ON COLUMN consumer_node_assignments.unacknowledged_partitions IS 'Per batch given to this node and not acknowledged in full: its partitions not acknowledged yet, one bit each (bit n is partition n). NULL before the first batch.';
COMMENT ON COLUMN consumer_node_assignments.unacknowledged_up_to IS 'Per batch in unacknowledged_partitions: its highest sequence.';
COMMENT ON COLUMN consumer_node_assignments.forgotten_up_to IS 'Highest sequence of the batches no longer remembered; an acknowledgement up to here covers only its own partition. NULL before the first batch.';
