---
type: fix
scopes: [rest-api, generation]
issues: [1610]
title: An application no longer misses generation results when one of its collector nodes stops or restarts.
---

When a collector node stopped, or came back under a new `X-EP-Node-Id`, another node took over its
share of the results. That node's next acknowledgement could then also mark results as delivered
that no node had received, and nothing reported it. An acknowledgement now only covers the results
the node was actually given. Right after the upgrade each node may receive its last batch once more,
as delivery has always been at least once.

The published clients need no change. A client of your own must send the `sequence` of the last
result it handled, also when that is lower than one it sent before. If it sends the highest sequence
it ever handled, it can be given the same results again after a node stops, and get stuck on them
when they fill its `limit`.
