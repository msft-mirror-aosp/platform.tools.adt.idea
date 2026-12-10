# Play Findings API (mirrored from google3)

The `.proto` files in this directory are mirrored from google3 with internal
Google API annotations (such as `google/api/field_behavior.proto`,
`google/api/resource.proto`, and `datapol`), internal `(-- ... --)` comments,
and directory prefixes in `import` paths stripped for Android Studio builds:

* `//depot/google3/google/play/developer/findings/v2main/`: `Finding`,
  `FindingData` and the per-type finding data, `InAppLocation`, and
  `ChecksState`.
* `//depot/google3/google/play/androidpublisher/v3/`:
  `compute_findings_request.proto` and `compute_findings_response.proto`.

## Finding data

`Finding.finding_data` is a `google.protobuf.Struct`. The server makes it by
printing the typed message for the finding's type, one of the per-type finding
data messages, as ProtoJSON (`FindingDataStructConverter` in google3). Android
Studio parses it back into that message, in `toTypedFindingData()` in
`StudioFindingsClient.kt`.

`Finding.deprecated_finding_data` is the typed field that `finding_data`
replaces. Android Studio does not read it, and leaves it out of the JSON that
it passes to Ask AI.

## How to port `.proto` files from google3
1. Build the proto targets in `google3`:
   ```shell
   blaze build //google/play/developer/findings/v2main:all //google/play/androidpublisher/v3:all
   ```
2. Copy the `.proto` files listed above into this directory and strip internal
   Google API options, imports, and comments.
3. For a finding type with new finding data, add the type and its message to
   `toTypedFindingData()`.

* **Future automation:** In the future, we will automate this mirroring and
  annotation-stripping process using a script / Copybara workflow (similar to
  how Play Vitals and Crashlytics protos are mirrored).
