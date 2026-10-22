# Draft for nightscout/AndroidAPS (NOT published)

**Title:** [Feature] QuickWizard: optionally start a Temp Target when a preset is executed

> Note: this proposal was prepared with the help of an AI assistant. The feature described below is
> already implemented and in daily use in a fork; code reference at the end.

### What is missing
A QuickWizard preset has `useTempTarget` (NEVER / ALWAYS), but that flag only tells the bolus
calculation to *take an already active* temp target into account. A preset cannot **start** a temp target.

For a user who eats the same approximate meal every day, that means two steps and two screens:
start "Eating soon" from the TT preset list, then tap the QuickWizard button. People forget the first
step, or do it after the bolus, when it no longer helps.

### Proposal
Per preset, an optional "Start temp target on execute":

| field        | meaning                                                        |
|--------------|----------------------------------------------------------------|
| `ttEnable`   | NEVER / ALWAYS (default NEVER, so existing presets are unchanged) |
| `ttReason`   | `CUSTOM`, `EATING_SOON`, `ACTIVITY` or `HYPOGLYCEMIA`          |
| `ttTarget`   | mg/dL, used when reason is `CUSTOM`                            |
| `ttDuration` | ms, used when reason is `CUSTOM`                               |

For the non-custom reasons the target and duration come from the existing TT preferences, so the
preset follows whatever the user configured there.

Behaviour:
* The TT is inserted with `insertAndCancelCurrentTemporaryTarget`, `Action.TT`, `Sources.QuickWizard`,
  and the button text as the note. It appears in Treatments and user entries like any other TT.
* In Wizard mode it is started on tap, **before** the bolus confirmation, so the loop and the pump see the
  target together with the bolus. In Insulin and Carbs modes it is started when the user confirms.

### Why this fits QuickWizard
A preset already stores an approximate carb amount and a bolus percentage (`carbs`, `percentage`).
Together with a TT this is the same idea as the auto-feeding / pre-bolus mode in the Medtrum closed loop:
a known-ish meal size, a fraction of the calculated dose given up front, and the loop made less
aggressive about the rise that follows. Today AAPS has the first two parts in one button and the third
part in a different screen.

### Compatibility
* New JSON keys with defaults; a preset without them behaves exactly as before.
* No database change, no new permissions.
* The patch touches `QuickWizardEntryData`, `QuickWizardEntry`, `QuickWizardEditor`, the management
  view model/state and `MainViewModel` (start of the TT). About 230 added lines in total.

### Open questions for maintainers
1. Should the TT start before or after the bolus is confirmed in Wizard mode? The fork starts it before.
2. Is a free `CUSTOM` target wanted, or only the three preference-backed reasons?
3. Should executing a preset while another TT is active replace it (current behaviour) or ask?

### Reference
Fork implementation (Kotlin, KMP layout): commits `c7721890a2` and `c7a38fe2e1` in
`JetFoxy/AAPS_fork`. I am happy to turn it into a PR if the project accepts it; I know
CONTRIBUTING.md excludes AI-authored PRs, so this is a proposal only.
