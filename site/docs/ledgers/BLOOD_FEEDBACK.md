# Blood Feedback Ledger (Retired)

This ledger is retired. **Do not append new entries here.**

All historical `BLD-001` through `BLD-045` entries were audited against `blood 0.0.23 (#5451f8f8)` (and `anomalyco/blood` `dev` `8b0ab1f1b`) on 2026-12-27 and drained upstream.

When you hit a Blood language, compiler, runtime, or stdlib bug or gap:

1. Search open and closed issues on [`anomalyco/blood`](https://github.com/anomalyco/blood/issues) for duplicates.
2. File directly on [`anomalyco/blood/issues`](https://github.com/anomalyco/blood/issues) with `--body-file` using its `.github/ISSUE_TEMPLATE/` (crashes, bugs, and corruptions first as P0/matching repo priority labels; feature requests as QoL; exact `blood --version`, OS/arch, and a minimal standalone repro with no Marrow dependency).
3. Keep public text clean: no private repo names, local user paths, tokens, model IDs, or em dashes. Report security issues privately per `anomalyco/blood`'s `SECURITY.md`.
4. Continue with your task.

## Frequently referenced legacy IDs in code comments

- `BLD-001` (never unload a Blood `--cdylib`): [`anomalyco/blood#2472`](https://github.com/anomalyco/blood/issues/2472)
- `BLD-006` (out-of-workspace `.Path` deps / symlinks): [`anomalyco/blood#8590`](https://github.com/anomalyco/blood/issues/8590), [`#7707`](https://github.com/anomalyco/blood/issues/7707), [`#4159`](https://github.com/anomalyco/blood/issues/4159)
- `BLD-035` (`--emit cdylib` stripping `c_sources` C symbols): [`anomalyco/blood#6676`](https://github.com/anomalyco/blood/issues/6676)
- `BLD-042` (stack-copying `with_box_mut` / `Shared.with_mutex`, unmerged branch stack slots, `view_of_mut` disjoint-field borrows, `std.Box.with_mut`): [`anomalyco/blood#5102`](https://github.com/anomalyco/blood/issues/5102), [`#7871`](https://github.com/anomalyco/blood/issues/7871), [`#4200`](https://github.com/anomalyco/blood/issues/4200), [`#8586`](https://github.com/anomalyco/blood/issues/8586), [`#8588`](https://github.com/anomalyco/blood/issues/8588)

For the full historical ledger, run `git log -p -- site/docs/ledgers/BLOOD_FEEDBACK.md`.
