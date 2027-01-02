---
type: fix
scopes: [rest-api, generation]
issues: [1610]
title: An application no longer misses generation results when one of its collector nodes stops or restarts.
---

When a collector node stopped, or came back under a new `X-EP-Node-Id`, another node took over its
share of the results. That node's next acknowledgement could then also mark results as delivered
that no node had received, and nothing reported it. An acknowledgement now only covers results the
node was certainly given; in doubt they are delivered again. Results that wait during the upgrade are
given in smaller batches, one partition at a time. Finish the rollout: servers of 2.2 keep the old
behaviour for as long as they run.
New counters, `epistola.collect.deliveries` and `epistola.collect.acknowledgements`, show a consumer
that is given the same results over and over.

The published clients need no change. A client of your own must send the `sequence` of the last
result it handled, also when that is lower than one it sent before. If it always sends its highest,
it can get stuck on the same results after a node stops.
