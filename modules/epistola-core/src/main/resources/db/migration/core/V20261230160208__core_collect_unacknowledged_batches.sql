-- What a consumer node was given by collect and has not acknowledged (#1610), one array element per
-- batch: the partitions it was read from and its highest sequence. An acknowledgement only names a
-- sequence, and may only cover what the node was given.
--
-- rollback-compatible: true
-- reason: Three nullable columns the previous release neither reads nor writes.
--
-- The previous release did not keep what it gave a node. That is at most everything so far from the
-- partitions the node has, and is recorded as one such batch: an empty history would say that it was
-- given nothing.

ALTER TABLE consumer_node_assignments
    ADD COLUMN unacknowledged_partitions BIGINT[],
    ADD COLUMN unacknowledged_up_to      BIGINT[],
    ADD COLUMN forgotten_up_to           BIGINT;

UPDATE consumer_node_assignments n
SET unacknowledged_partitions = ARRAY[(SELECT bit_or(1::bigint << p::int) FROM jsonb_array_elements_text(n.partitions) AS p)],
    unacknowledged_up_to      = ARRAY[(SELECT last_value FROM generation_results_sequence_seq)]
WHERE jsonb_array_length(n.partitions) > 0;

COMMENT ON COLUMN consumer_node_assignments.unacknowledged_partitions IS 'Per batch given to this node and not acknowledged in full: its partitions not acknowledged yet, one bit each (bit n is partition n). NULL before the first batch.';
COMMENT ON COLUMN consumer_node_assignments.unacknowledged_up_to IS 'Per batch in unacknowledged_partitions: its highest sequence.';
COMMENT ON COLUMN consumer_node_assignments.forgotten_up_to IS 'Highest sequence of the batches no longer remembered; an acknowledgement up to here covers only its own partition. NULL before the first batch.';
