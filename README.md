# MobileMoE Chat — Android PTE local inference

**Status (2026-12-07): source candidate prepared; full project import and Android compilation pending.**

This repository is for the standalone MobileMoE Android app, not Orbit or the historical map game.

Import the consolidated archive `MobileMoEChat-work-baseline.zip` (provided to the owner in the ChatGPT conversation). SHA-256: `16cf8a402a093b40d5baeffe5842ad0711a9def1b5318b31f56449bd760f898d`. Extract the contents of the inner MobileMoEChat directory at repository root on a new branch. The archive contains the merged W2/W3/W5 overlays, original runner and feature backends. The README in the archive can replace this bootstrap README. Read docs/WORK_HANDOFF.md first.

Local checks: Java feature tests 144/144; Java helper tests 12/12 and preflight 10/10; stream parser 7256 combinations; static checks 0 errors/warnings; compile-risk checker 46 Kotlin files 0 errors/warnings; two workflow files pass structural checks; four selected CI integration tests pass. Full CI selftest timed out locally. No Android build, APK or real-device inference has been verified.

Runner SHA-256: `72bdd7d2a878005bb31298eb6541ec9c1864f97ea8914e470dc2413740976455`, aarch64 Android PIE, revision `4776f71b6f0daa5dfc7d758d5836fc1cc0d40154`. Verify source, licensing and redistribution rights before public distribution. Do not commit model weights, credentials, private screenshots, production signing keys, or other unrelated files. The bundled public CI test key is never a production key.

Official model collection: https://huggingface.co/collections/facebook/mobilemoe (S/M/L PTE IDs verified, gated access, noncommercial research license).

Next: import candidate, complete Compose UI, run actual Android build and tests, validate runner with official PTE+tokenizer on ARM64, then validate full device workflow. See docs/WORK_HANDOFF.md in the archive. No formal release until all applicable gates and owner approval.
