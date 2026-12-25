# 0005: Bounded pipeline graphs and tenant boundaries

- **Status:** Accepted

## Context

Pipeline orchestration grew from linear stages into a persistent graph with fan-out,
approvals, conditions, loops, sub-pipelines and tenant sharing. Unbounded graphs or
cross-tenant execution would make cancellation, quotas and authorization hard to reason
about.

## Decision

- Graphs are bounded, static and acyclic at admission time. Conditions, joins, matrices,
  controlled loops, sub-pipelines and same-tenant chains are allowed within explicit
  limits; arbitrary cyclic graphs, cross-cluster scheduling, unbounded fan-out or loops and
  runtime graph mutation are not.
- Execution is persistent and resumable. Runs move through explicit states, stages record
  attempts and results, and cancellation requests are durable intent interpreted at safe
  boundaries.
- Cross-tenant chains and portable template sharing require explicit, scoped, revocable
  and bidirectional grants and are disabled by default. Tenant and global quotas,
  resource locks and admission queues bound concurrent work.
- Pipeline stores are split into consumer-sized facets; code that needs the aggregate store
  is registered in a shrink-only baseline.

## Consequences

- New graph features must extend validation and admission limits, not bypass them.
- Authorization remains deny-by-default at the use-case layer, with route inventories and
  row-scope checks covering the graph endpoints.
- Deleting a definition is soft while active runs exist, preserving run history and audit
  evidence.
