# Play Findings `finding_data` Struct schemas

The `.proto` files in this directory define the typed schemas Android Studio
uses to parse `Finding.finding_data` (`google.protobuf.Struct`) in
`toTypedFindingData()` in `StudioFindingsClient.kt`.

**Do not drop this directory** when syncing the public API protos in `../` from
`google/play/developer/findings/v2main/`. These per-type protos were moved out
of `v2main`, but the server still serializes them into `Finding.finding_data` as
ProtoJSON (`FindingDataStructConverter`).

## Source in google3

Mirrored from
`//depot/google3/java/com/google/play/console/publishingapi/findings/service/converters/proto/`:

* `app_optimization_bad_behavior_finding_data.proto`
* `app_optimization_weak_finding_data.proto`
* `drm_app_compat_finding_data.proto`
* `edge_to_edge_compat_finding_data.proto`
* `lab_crash_finding_data.proto`
* `large_screens_finding_data.proto`
* `vitals_anomaly_finding_data.proto`
* `vitals_bad_behavior_finding_data.proto`
* `vitals_device_bad_behavior_finding_data.proto`

## How to port from google3

1. Build
   `//java/com/google/play/console/publishingapi/findings/service/converters/proto:all`
   in `google3`.
2. Copy updated `.proto` files here, keeping:
   * `syntax = "proto3"` (google3 uses `edition = "2024"`, which Studio's
     `protoc` does not support yet). Mark scalar fields `optional` wherever
     google3's effective field presence is `EXPLICIT` (no file-level
     `features.field_presence = IMPLICIT`, or a field-level
     `[features.field_presence = EXPLICIT]` override — currently
     `AppOptimizationBadBehaviorFindingData` score fields and
     `LargeScreensDeviceInfo.android_sdk_version`).
   * `package` / `option java_package = "com.android.tools.idea.findings.proto"`
     with `option java_multiple_files = true;`.
   * Internal google3 comments and unannounced product names/URLs stripped
     (this repo mirrors to public AOSP).
3. For a finding type with new finding data, wire it into
   `toTypedFindingData()` in `StudioFindingsClient.kt`.
