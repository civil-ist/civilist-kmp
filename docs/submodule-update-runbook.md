# Submodule update runbook

Use this procedure when a protocol or storage change has to travel through the nested dependency
chain. It preserves the reusable part of the older `submodule-refresh.md` and
`confederation-submodule-update.md` records without their point-in-time commits, test counts, or
unfinished work. This is a procedure, not a report that these checks were run for a particular
change.

## Chain and ownership

The usual order is bottom up:

1. `secp256k1-zkp`
2. `secp256k1-kmp`
3. `bitcoin-kmp`
4. `lightning-kmp`
5. `lightning-kmp-app`
6. Giza

Confirm the actual change belongs at each level before adding work there. Some changes begin above
the bottom native module; do not force every level to carry a new commit merely to keep the order.
The required outcome is that every parent builds against the exact child revision it declares.

Use a separate clean worktree for each level. Keep generated artifacts, local deployment secrets,
and device data out of commits. Confirm the owner-approved remote and tracked branch before any
push; never substitute an unrelated mirror or make an external commitment on an owner's behalf.

## Bottom-up procedure

1. **Read the contract first.** Identify the wire format, derivation, state-transition, storage, or
   ABI constraints and every consumer that depends on them. Note which changes are protocol and
   which are only build/distribution.
2. **Pin the child revision.** Build and review it on its own. Run its relevant unit, native,
   binding, and platform checks, including ABI/export checks when native functions changed.
3. **Advance the parent pointer only after the child is green.** Update the parent's submodule or
   dependency declaration to the exact reviewed child commit. Run `git submodule update --init
   --recursive` in every checkout that will be built, including worktrees and build machines.
4. **Build the parent against that exact child.** Run the closest affected tests first, then the
   parent suite and required target builds. Do not treat a JVM-only success as proof of Android or
   iOS native linkage.
5. **Record the evidence.** Keep the 40-character child and parent commits, tests actually run,
   target coverage, generated-artifact requirements, and every skipped check with its reason.
6. **Repeat to Giza.** At the app level, run the relevant protocol, migration, and platform checks.
   When Magpie-managed versions change, update the catalogue and `gradle/magpie.lock` together and
   retain all required root/JVM/Android/iOS entries before restoring frozen-lock resolution.
7. **Validate upgrades in place.** For dogfooding devices, preserve application id, signing
   identity, local databases, MLS state, and key shares. Do not uninstall before installing an
   upgrade. Run migration tests first, back up desktop data directories before risky upgrades, and
   record explicitly when device or real-relay validation was not performed.
8. **Publish bottom up only with approval.** Push the child first, then each parent after it is
   green against the published child. Fast-forward tracked branches only after the full chain is
   green, and do not push unreviewed fixup chains or experimental feature branches to a production
   branch.

## Merge/review checklist

- [ ] Every parent declaration names the intended reviewed child commit; no accidental `main`/`master`
      drift or nested submodule was left uninitialized.
- [ ] Native and platform artifacts required by the change were produced and loaded, not merely
      compiled on JVM.
- [ ] Database and state migrations preserve existing profiles; no downgrade or signing-identity
      change forces a data-wiping reinstall.
- [ ] Protocol and non-secret logs contain no seeds, private keys, session secrets, or credentials.
- [ ] `git diff --check`, relevant brand/wallet/Magpie audits, and the affected tests pass.
- [ ] Test results and unfinished platform/device checks are recorded separately; “built and
      JVM-tested” is not described as device-validated.
- [ ] Final commit ids are pinned before PR review and any later amendment is revalidated.

For the historical account of reduced FROST enrollment and the distributed confederation API moving
through this chain, see [retired/submodule-refresh.md](./retired/submodule-refresh.md) and
[retired/confederation-submodule-update.md](./retired/confederation-submodule-update.md).
