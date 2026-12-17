# Play Findings API (mirrored from google3)

The `.proto` files in this directory mirror the public Play Findings API from
google3, with internal Google API annotations (`google/api/*`, `datapol`),
internal `(-- ... --)` comments, unannounced product names/URLs (this repo
mirrors to public AOSP), and directory prefixes in `import` paths stripped for
Android Studio builds:

* `//depot/google3/google/play/developer/findings/v2main/`:
  `checks_state.proto`, `documentation_link.proto`, `finding.proto`,
  `in_app_location.proto`
* `//depot/google3/google/play/androidpublisher/v3/`:
  `compute_findings_request.proto`, `compute_findings_response.proto`

For the typed `Finding.finding_data` (`google.protobuf.Struct`) schemas—which
are no longer in `v2main` and **must not be dropped** during public-API
syncs—see [`finding_data/README.md`](finding_data/README.md).

## How to port from google3

1. Build `//google/play/developer/findings/v2main:all` and
   `//google/play/androidpublisher/v3:all` in `google3`.
2. Copy the `.proto` files listed above here and strip internal annotations,
   internal comments, unannounced product names/URLs, and import prefixes.
3. Sync `finding_data/` per [`finding_data/README.md`](finding_data/README.md).

* **Future automation:** Automate mirroring and annotation stripping via a
  script or Copybara workflow (like Play Vitals and Crashlytics).
