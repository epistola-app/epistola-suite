-- What a consumer node was last given by collect (#1610): the partitions of the last batch it
-- received and that batch's highest sequence. An acknowledgement is only applied to those
-- partitions, so it cannot skip a result in a partition the node took over afterwards.
--
-- rollback-compatible: true
-- reason: Two nullable columns the previous release neither reads nor writes.

ALTER TABLE consumer_node_assignments
    ADD COLUMN delivered_partitions INTEGER[],
    ADD COLUMN delivered_up_to      BIGINT;

COMMENT ON COLUMN consumer_node_assignments.delivered_partitions IS 'Partitions of the last non-empty batch collect returned to this node; an acknowledgement covers these. NULL until one is returned.';
COMMENT ON COLUMN consumer_node_assignments.delivered_up_to IS 'Highest sequence in that batch. An acknowledgement above it is ignored. NULL until one is returned.';
