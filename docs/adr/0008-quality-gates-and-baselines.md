# 0008: Quality gates, inventories and shrink-only baselines

- **Status:** Accepted

## Context

The project has many cross-cutting contracts: routes, frames, actions, menus, migrations,
audit verbs, resource lifecycles, package boundaries and code-health ratios. Prose
documentation drifts, and one-off cleanups regress without a mechanical check.

## Decision

- Every published surface and code-health metric has an inventory test with a floor or a
  shrink-only baseline. A baseline row records existing debt; new debt fails and rows
  disappear only when the underlying issue is fixed.
- Formatting and static analysis run in the delivery gates: Spotless formatting,
  Error Prone, PMD and SpotBugs with registered baselines, plus clone detection.
- Documentation claims that can be computed from the tree are checked against it. Readings
  that require an external run (coverage, SBOM counts) carry the date they were measured.
- Machine-readable baselines live in TSV files next to the tests. `docs/QUALITY-BASELINE.md`
  is the human gate guide; `docs/quality-baseline.tsv` holds the date-stamped readings, and
  `DocClaimInventoryTest` ties its tree-derived rows to the owning baseline files and committed
  tree.
- Architecture decisions move to `docs/adr/`; code comments keep local invariants and link
  to the relevant record instead of narrating project history.

## Consequences

- A real fix that lowers a baseline must regenerate the baseline in the same change.
- New tests that print to stdout must be registered with a truthful reason in the print
  inventory, and inventories that scan source text must ignore license headers.
- Generated contract modules are byte-checked, and documentation claims are inventory
  inputs rather than informal prose.
