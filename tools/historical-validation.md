# Historical timing validation

The source export contained 700 LOG, 4,895 DAT and 9,788 EMF files. 691 runs had matching sample identities, seven expected DAT measurement stages and a terminal LOG cleanup trace. 690 runs had all 14 expected vector plots. Runs missing one plot retained its corresponding LOG scan closure (1 total).

The lowest match rate for recognized parent LOG commands with action and argument checks was 95.3%. Alignment permits small line shifts when edits change the published line numbers. DAT headers establish the calendar date and measurement identity. Binary EMF isotope labels and filename timestamps corroborate the corresponding LOG scan events. Separate runs can reuse a sample label when their measurement numbers are distinct. Accepted reused labels totaled 1.

17 of the 17 script copies in the archive have the same executable commands as the packaged versions.

## Finish time and photo timing

The endpoint is reconstructed from the final `valves_start.s54` cleanup, its logged `open26.s54` launch immediately before the `valves_start` signal, and the final five-second parent wait. Whole-run evaluation starts at the first LOG action. The reconstruction adds rounding slack and models the time within the photographed command. Unlogged intervals are constrained by logged entry or exit events and the intervening fixed waits. Validation uses the reconstructed endpoint and timestamped commands.

## Planner durations

Each accepted run has equal weight. Planner defaults use the median rounded to the nearest minute. Calibrations and lineblanks span the first logged action through reconstructed cleanup. For Sample, the planner adds the duration to Open. The first logged inlet valve opening after the manual-open prompt approximates this time. The whole sample script also includes preparation and time spent waiting for the operator. Recorded split runs are included.

| Entry | Runs | Median (min) | 5th–95th percentiles (s) |
| --- | ---: | ---: | ---: |
| Big cal | 270 | 286 | 16,921–17,370 |
| Lineblank | 91 | 283 | 16,738–17,140 |
| Sample | 47 | 278 | 16,627–17,054 |
| Sample (whole script) | 47 | 314 | 17,165–20,930 |
| Small cal | 283 | 285 | 16,913–17,307 |

## Chronological holdout

The first 552 accepted runs trained the holdout model. The latest 139 runs, beginning 2026-11-03 07:48:44, were held out entirely. Mid-run observations cover helium and neon split decisions and post-join anchors, the CKX cryostat wait exit, and sample-type switches for helium, neon and argon. Observations from the same run share an endpoint. Split stage replay uses the actual gas count only for that separate, conditional validation.

Whole-run profiles covered 138 of 139 runs. Mid-run profiles covered 834 of 834 anchors.

| Evaluation | Group | Scored | Median absolute error | 90th-percentile absolute error | Covered by range |
| --- | --- | ---: | ---: | ---: | ---: |
| Whole run | All | 138 | 26 s | 1519 s | 118/138 (85.5%) |
| Whole run | No split | 93 | 43 s | 1876 s | 78/93 (83.9%) |
| Whole run | Split | 45 | 21 s | 820 s | 40/45 (88.9%) |
| Whole run | Calibration | 95 | 19 s | 142 s | 85/95 (89.5%) |
| Whole run | Line blank | 16 | 18 s | 266 s | 15/16 (93.8%) |
| Whole run | Water evening | 26 | 1523 s | 3217 s | 17/26 (65.4%) |
| Whole run | Air evening | 1 | 358 s | 358 s | 1/1 (100.0%) |
| Mid-run | All | 834 | 12 s | 65 s | 812/834 (97.4%) |
| Mid-run | No split | 564 | 12 s | 63 s | 562/564 (99.6%) |
| Mid-run | Split | 270 | 13 s | 70 s | 250/270 (92.6%) |
| Mid-run | Calibration | 576 | 10 s | 62 s | 565/576 (98.1%) |
| Mid-run | Line blank | 96 | 8 s | 64 s | 96/96 (100.0%) |
| Mid-run | Water evening | 156 | 24 s | 72 s | 147/156 (94.2%) |
| Mid-run | Air evening | 6 | 664 s | 1769 s | 4/6 (66.7%) |
| Conditional split stage | All | 270 | 7 s | 23 s | 254/270 (94.1%) |
| Conditional split stage | No split | 229 | 7 s | 23 s | 216/229 (94.3%) |
| Conditional split stage | Split | 41 | 7 s | 18 s | 38/41 (92.7%) |

The final holdout contains 5 of the 5 accepted water runs with splits. The separate replay evaluates the water split runs against earlier data only. A conditioned split stage was scored only when an earlier example of that count was available.

| Evaluation | Group | Scored | Median absolute error | 90th-percentile absolute error | Covered by range |
| --- | --- | ---: | ---: | ---: | ---: |
| Whole run | Water split replay | 5 | 427 s | 1636 s | 5/5 (100.0%) |
| Mid-run | Water split replay | 30 | 6 s | 370 s | 22/30 (73.3%) |
| Conditional split stage | Water split replay | 5 | 2 s | 4 s | 5/5 (100.0%) |

## Coverage and exclusions

| Script | Accepted runs | Observed He, Ne split counts (frequency) |
| --- | ---: | --- |
| `blank-v2closed.s54` | 91 | 0, 0 (91) |
| `cal1big.s54` | 63 | 0, 0 (63) |
| `cal1small.s54` | 80 | 0, 0 (80) |
| `cal2big.s54` | 53 | 0, 0 (4), 0, 1 (49) |
| `cal2small.s54` | 72 | 0, 0 (72) |
| `cal3big.s54` | 54 | 0, 0 (6), 0, 1 (48) |
| `cal3small.s54` | 63 | 0, 0 (63) |
| `cal4big.s54` | 54 | 0, 0 (4), 0, 1 (50) |
| `cal4small.s54` | 67 | 0, 0 (67) |
| `cal5big.s54` | 46 | 0, 0 (3), 0, 1 (43) |
| `cal5small.s54` | 1 | 0, 0 (1) |
| `sample-air-evening.s54` | 2 | 0, 0 (2) |
| `sample-water-evening.s54` | 45 | 0, 0 (40), 1, 0 (3), 1, 1 (1), 1, 2 (1) |

The asset is regenerated from all accepted runs after holdout scoring. Calibration profiles can use timing-equivalent remaining commands from standards with the same pipette size. Day-water profiles require an equivalent suffix and are labelled accordingly. Air-evening has 2 historical runs, 1 in the final holdout. Its evidence is sparse. Operator stretches and unmapped revision spans can reduce profile coverage or widen ranges.

File modification audit only. 9,788/9,788 EMF files matched their filename timestamps within two seconds under Europe/Berlin local time, with a maximum difference of 1.20 s. Copy metadata did not affect run inclusion or timing.

## Net effect of a split

Each split span starts at the parent RGA branch choice. Helium is compared through the following neon decision to isolate its delay from a later neon split. Neon is compared through the modeled finish to allow for overlap after the initial measurement join. The model subtracts a zero-split baseline for the same script and can borrow one from its timing-equivalent calibration family when needed. Gross loop duration is measured between RGA decisions. A small observed delay can be within normal zero-split variation. Projections use the largest count with a detectable net delay to estimate how much split work overlapped other activities.

| Script | Gas | Count | Net extra time (median) | Matching runs |
| --- | --- | ---: | ---: | ---: |
| `cal2big.s54` | Ne | 1 | 3 s | 49 |
| `cal3big.s54` | Ne | 1 | 1 s | 48 |
| `cal4big.s54` | Ne | 1 | 2 s | 50 |
| `cal5big.s54` | Ne | 1 | 0 s | 43 |
| `sample-water-evening.s54` | He | 1 | 358 s | 5 |
| `sample-water-evening.s54` | Ne | 1 | 3 s | 1 |
| `sample-water-evening.s54` | Ne | 2 | 507 s | 1 |

Gross cycle medians were 689 s for He (5 cycles) and 718 s for Ne (193 cycles).

### Excluded LOG records

9 records were excluded.

- Backwards clock (4).
- Missing matching DAT (1).
- Missing or extra LOG measurement numbers (4).

### Invalid input files

- DAT files with missing DAT baseline (2).
- DAT files with missing DAT isotopes (1).
- EMF files with invalid EMF header (1).

## Supplied photo position

`cal5small.s54` line 336 has a typical remaining time of 4,877 s and a modeled range of 4,325–5,428 s from 1 run with direct observations. Its script-only lower bound is 3,146 s. The median logged cryostat exit was 4,815 s before the modeled finish.

## KF and turbo milestones

Each estimate takes the median of paired offsets from the highlighted command to the milestone within the same historical run. The marker is the entry boundary of the next active instruction. KF uses the logged trap valve entry in calibrations and blanks, or the PGF script launch directly after the final inlet valve closes in samples. Turbo uses the logged valve 6 close plus the short valve dispatch measured elsewhere in that run. Its estimate excludes the following `stop_and_wait(msr_X)` duration. The turbo endpoint remains a reconstruction. Child offsets can be negative when the parent has already passed the marker. Transfers require equivalent instructions through the same marker. For calibration positions with an existing finish profile, KF transfer starts at the valve opening or fixed trapping wait, and turbo transfer starts after both split and measurement joins. These transfers pool paired offsets across runs with the same pipette size and equivalent remaining instructions.

| Marker | Reconstructed from | Accepted runs |
| --- | --- | ---: |
| KF | following script launch | 47 |
| KF | trap valve entry | 644 |
| TURBO | valve dispatch before synchronization | 598 |

Held-out offsets are scored at a known event timestamp. On a blocking instruction the photo model includes the time spent on that command, so the error at the logged exit can include this phase difference.

| Marker | Held-out observation | Scored / eligible | Median absolute error | 90th-percentile absolute error |
| --- | --- | ---: | ---: | ---: |
| KF | first action | 138/139 | 23 s | 1595 s |
| KF | trap valve opens | 139/139 | 1 s | 2 s |
| TURBO | CKX cryostat wait exits | 122/122 | 62 s | 73 s |
| TURBO | first action | 121/122 | 23 s | 1545 s |

| Example | KF offset | Turbo offset |
| --- | ---: | ---: |
| `cal2small.s54:9` | 3,564 s | 15,244 s |
| `cal5small.s54:336` | Reached by source order | 2,996 s |
| `cal7big.s54:74` | 602 s | — |
| `cal7big.s54:336` | Reached by source order | 3,005 s |
| `sample-water-evening.s54:9` | 4,727 s | 16,978 s |

The asset adds 21,606 milestone positions, including 735 equivalent-instruction transfers.

The shipped UTF-8 TSV contains 43,071 finish profiles, milestone offsets, and aggregate split statistics (4,266,640 bytes). It omits sample IDs, raw LOG entries, readings and plots.
