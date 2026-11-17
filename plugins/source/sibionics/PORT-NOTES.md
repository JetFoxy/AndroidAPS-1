# Sibionics source module — P1 port notes

Test task used by P1 (`<TEST>`): `:plugins:source:sibionics:jvmTest` (jvm target; corpus lives in `jvmSharedMain`, see build.gradle.kts).

Exclusion log — every JugglucoNG file NOT ported in P1 gets a line here with its reason.
- SibionicsStartupRecovery.kt + SibionicsStartupRecoveryTest.kt — deferred to Task 4 (depends on SibionicsAlgorithmRebuilder/SibionicsAlgorithmContext, algorithm-layer cluster).
- SibionicsObservationCadenceTest.kt — deferred to Task 4 (references SibionicsReplayHarness / sensor-observation types from the algorithm layer).
- SibionicsProbeSensitivityTest.kt — deferred to Task 4/P2 (exercises SibionicsRegistry.buildIdentity gating alongside the decoder; the decoder itself is covered by the probe TSV replay in the registry tests). Registry is P2.
- SibionicsSessionRestartPersistenceTest.kt — deferred to P2 (android.content.Context/SharedPreferences registry persistence).
- SibionicsDeviceBindingTest.kt — deferred to P2 (exercises SibionicsRegistry/SensorBluetooth binding, 33 body references).
- SibionicsProbeSensitivityTest.kt — deferred to P2 (SibionicsRegistry.buildIdentity).
