## What changed

<!-- One or two sentences: what this pull request does and why. -->

## Related

<!-- Issue / design note / contract change this relates to. -->

## Verification

<!-- Which gates did you run, and what did they show? e.g.
     `./mvnw -B -ntp -Pstandalone clean verify`
     `cd ui && pnpm test:coverage && pnpm check && pnpm typecheck && pnpm build`
-->

- [ ] I ran the standalone gate (`./mvnw -B -ntp -Pstandalone clean verify`).
- [ ] If I changed `ui/src`, I ran `pnpm build` so the committed assets are in sync.
- [ ] If I changed the HTTP surface, I updated `docs/API.md` / `docs/API.en.md` and ran `bash tools/regen-contract.sh`.
- [ ] If I changed a controller record/router or `ui/src`, the rebuilt slot matches (`pnpm build`, `UiSlotFreshnessTest`).
- [ ] If I added a migration, it exists for SQLite, MySQL and PostgreSQL (or has a documented parity note).
- [ ] If I split a controller/record/file or removed an empty catch, I regenerated the matching
      `next-archtests/*-baseline.tsv` ratchet (only shrinking; new files stay below the 400-line ceiling).
- [ ] If I added/removed/renamed a document, I updated the `next-archtests` inventories.
- [ ] I added a `CHANGELOG.md` entry for user-visible changes.

## Notes for reviewers

<!-- Anything that is easy to miss, or anything you deliberately did not do. -->
