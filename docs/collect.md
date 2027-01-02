# Collect: delivering every result once

How the collect feed (`/api/tenants/{tenantKey}/generation/collect`) hands out generation results
without losing one, and the lock it uses to do so. Measured limits are in
[Collect performance](collect-performance.md), a dated record.

## The feed in brief

Every rendered document emits one row into `generation_results`
(`EmitGenerationResult`). Each row gets a `sequence` from one global Postgres sequence and lands in
one of 64 partitions. A consumer polls (`FetchGenerationResults`): it receives the rows after its
cursor in each partition it owns, ordered by `sequence`, and acknowledges the highest one it
received on its next poll (`AcknowledgeGenerationResults`). The acknowledgement moves the cursors of
the partitions that batch came from up to that sequence. One poll is one command,
`CollectGenerationResults`.

Delivery is **at least once**, for as long as results are kept
(`epistola.partitions.generation-results-retention-months`): a result can arrive twice, for example when nodes come and
go, but is never skipped.

## The problem: numbers are handed out at insert, rows become visible at commit

A row's `sequence` is drawn when it is inserted, but the row only becomes visible when its
transaction commits, and transactions commit in whatever order they finish:

```
emit A:  draws 1000 … still committing (slow disk, GC pause, network to the database)
emit B:  draws 1001 → commits
poll:    sees 1001, delivers it; the consumer acknowledges 1001 → cursors move past 1000
emit A:  commits → 1000 is visible, but below every cursor: never delivered
```

Nothing logs an error: the server considers 1000 delivered. It happens when emits overlap and their
commit times vary, more often with more render workers, more nodes and a busier database. The 2.0
load test lost 13 of 50,000 results this way before the fix, and 1 of 5,000 with batches of 50.

## The fix: a poll delivers only up to where nothing is still in flight

`EmitsInFlight` marks every emit that has not committed yet, and a poll waits for those before it
moves past their numbers.

1. **An emit** takes a **shared**, transaction-scoped advisory lock
   (`pg_advisory_xact_lock_shared`, keyed per tenant: `EPIS` and `hashtext(tenant_key)`) before it
   draws its sequence. Postgres releases it when the transaction commits or rolls back. The lock
   protects no data: it only makes the open emit visible in `pg_locks`, across every node, since all
   nodes share the database.
2. **A poll**, which serves one tenant:
   1. reads the highest sequence handed out so far (`generation_results_sequence_seq`);
   2. reads, from `pg_locks`, which transactions hold that tenant's lock at that moment;
   3. waits until those transactions have finished, then delivers rows up to that sequence.

**Why that is watertight:** a sequence at or below the one read in step 1 was drawn before step 1,
by an emit that already held the lock then, so it is one the poll waits for. An emit that starts
after step 1 draws a higher sequence, which the poll does not deliver this time.

**Why per tenant:** a poll only delivers its own tenant's rows, so only that tenant's open emits
can hold one back. Another tenant's slow emit therefore never delays this feed. Two tenants whose
keys hash to the same value share a lock; a poll then also waits for the other's emits, which is
slower but still correct.

### No deadlocks, no waiting emits

- **No deadlock is possible.** Every emit takes the lock in shared mode, and shared holders never
  block each other. Nothing ever takes it exclusively, and the poll takes no lock at all: it only
  reads `pg_locks`. With nobody waiting on the lock, there is no cycle.
- **Emits never wait.** Taking a shared lock that nobody holds exclusively is immediate. A render is
  never slowed by a consumer's poll.
- **A poll's wait is bounded.** It waits only for the emits already in flight, normally a few
  milliseconds. After two seconds (`FetchGenerationResultsHandler.IN_FLIGHT_WAIT`) it returns an
  empty page with `hasMore: true`, and the consumer polls again; nothing is skipped. A rolled-back
  emit leaves a permanent gap in the sequence, which does not stall delivery: its lock is gone, so
  nobody waits for it.
- **A poll with nothing new** stops after reading its cursors and the highest sequence, without
  looking at locks.

### Alternatives considered

- **Gap detection** (deliver only up to the first missing number): sequences have permanent gaps
  (rolled-back emits, cached sequence values), and numbers are global across all 64 partitions while
  a consumer sees only its own, so a gap cannot be told from a number that is still coming.
- **A gap-free counter row**, taken just before commit: its row lock makes emits commit in number
  order, but it serialises the last step of every emit across all nodes, capping throughput.
- **Numbering at insert, closer to the commit**: shrinks the window, never closes it.
- **The transaction id and `pg_snapshot_xmin`**: lock-free, but waits for every open transaction in
  the database, so one long report or migration would hold delivery back.
- **Acknowledging per result**: removes ordering from the problem, but writes once per result and
  changes the collect protocol.

## What an acknowledgement covers

A consumer's partitions are divided over the nodes that poll for it, and move when a node joins or
stops. Sequences are global, so a partition a node has just taken over can hold results _below_ a
sequence that node already acknowledged for its other partitions:

```
alice:  is given 1000 (partition 3), stops before acknowledging it
bob:    is given 1001 (partition 8), handles it
bob:    polls with acknowledgeUpTo 1001, and now has partition 3 as well
```

Applying 1001 to all of bob's partitions would mark 1000 delivered, though no node handled it
(#1610).

The number does not say which batch it is about, and there can be several it fits: a partition moved,
a handler failed, a response was lost, a client retried while the server was still working on its
first poll. So the server remembers the batches a node was given and has not acknowledged
(`RecordNodeDelivery`, on `consumer_node_assignments`): of each, its partitions and its highest
sequence. An acknowledgement then moves the cursor of

- **the partition of the result it names**, always. Whoever knows that sequence was given the result,
  and with it everything before it in that partition;
- **another partition only when it is in every remembered batch the number can be about.** Whichever
  batch the client meant, it was given those results. The batches of the consumer's other nodes count
  too: nodes may keep what to acknowledge in one place, and send each other's.

What is not covered is delivered again. An acknowledgement counts once: the published clients repeat
theirs on every poll, and keep sending the old one when a handler fails. After bob is given 1000 and
fails to handle it, he sends 1001 again; that is acknowledged already, and says nothing about 1000.
When he does handle it he sends 1000, which is lower than what he sent before, and is applied.

The rule is `UnacknowledgedBatches`, and holds for any order of polls, acknowledgements and
responses, also when two processes use one node id or nodes send
each other's acknowledgements. `UnacknowledgedBatchesTest` tries every order in a
small world and random ones in a larger; `CollectRandomOrderIT` does so through the database.

What the server remembers is bounded: eight batches per node, which only adds up while partitions move
and batches go unacknowledged. An acknowledgement that can be about a forgotten one covers its own
partition only. A node that is gone is kept until the results it did not acknowledge are
(`StaleConsumerNodeReaper`), since a paused one may still acknowledge them.

Versions up to 2.2 kept no record, so what they gave may still be acknowledged without the server
knowing what it was about. For a tenant from before the upgrade, `collect_history_starts` has the last
sequence of then. For as long as results up to there wait, a batch is read from one partition
(`UnacknowledgedBatches.givenFrom`), with `hasMore` set. An acknowledgement of something the server has
no record of covers its own partition, and with such batches it cannot be taken for one that spans more. That ends by itself, when
the consumer has acknowledged what waited: at least one poll for each partition that has such results,
more where they do not fit in one batch.

One case is left: while servers of 2.2 or before still run beside this version, or again after a
rollback to one, they apply an acknowledgement to all of a node's partitions, and keep no record of
what they give. The guarantee starts when the last of them has stopped.

**A client must acknowledge the last result of the last batch it handled, not the highest sequence
it has ever seen.** The published clients do. The contract can be read either way: its schema says
"the last successfully processed result", the endpoint's text "the highest `sequence` you
successfully handled". A client that does the latter sends 1001 again after handling 1000, which is
exactly what a client that failed to handle 1000 sends, so the server has to assume the failure. The
client loses nothing, but

- is given 1000 again on every poll, until a newer result is in its batch;
- never reaches a newer result when the older ones fill its whole page (`limit`). It is stuck until
  it forgets its highest sequence, for example by restarting.

### Alternatives considered

- **Only partitions the node already had before this poll**: a `/ping` changes a node's partitions
  too, without delivering anything, and a repeated acknowledgement after a failed handler would
  still skip results.
- **Only the last batch given to the node**: a late or lost response makes the last batch another one
  than the client's.
- **An opaque position in the response that the client sends back**: exact, and the only
  thing that helps a client that sends its highest sequence, but needs a change to the contract and to
  every client (epistola-contract#171).

## What to watch

`epistola.collect.inflight.wait` (a timer, tag `outcome`):

- its count is how many polls found emits in flight and waited, and its time how long;
- `outcome=settled`: the emits finished and the poll delivered;
- `outcome=timed_out`: the poll hit the two-second limit and delivered nothing; the next poll
  retries. A steady stream of these means emits stay open for seconds (a stuck render, a database
  under pressure), and is worth investigating.

A timed-out poll is also logged at WARN.

`epistola.collect.deliveries` (a counter of batches, tag `outcome`):

- `outcome=new`: a batch the node was not given before;
- `outcome=again`: it ends where a batch the node has not acknowledged ends. Now and then is normal. A
  steady stream without `new` means a consumer is not getting on: its handler keeps failing, or it
  acknowledges the highest sequence it ever handled (see above).

`epistola.collect.acknowledgements` (a counter, tag `outcome`):

- `outcome=applied`: it covered the batch it was about;
- `outcome=repeated`: acknowledged already, which is what most polls send;
- `outcome=partial`: it was not certain which batch it was about, so it covered one partition and the
  rest is delivered again. Expect some after an upgrade;
- `outcome=unknown`: it named no result of the tenant that is still kept.
