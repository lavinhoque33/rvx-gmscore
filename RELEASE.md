<!-- Modified by lavin33, 2026-12-04 -->
# RVX GmsCore 0.3.19.252432-rvx.1

First RVX companion release, based on microG 0.3.19.252432. Android package `app.rvx.android.gms`, version
code `252432382`. Install **one** APK. No YouTube or YouTube Music APK is included.

- **Lite** keeps account sign-in, messaging and QR/barcode scanning without the face and document scan models.
- **Full** adds face detection and document scanning. Switch editions by installing over the existing app.
- Choose **arm** for most Android phones, **intel** for x86 devices, or **universal** for all four ABIs.
- Cloud Messaging uses the RVX registration and delivery actions. Reopening the companion after a force-stop
  restores scheduled device registration and reconnects messaging when enabled.

## Before installing

Your clients must use **GmsCore support → GmsCore vendor group ID → RVX GmsCore** (`app.rvx`). The existing
ReVanced default is unchanged. With a CLI that accepts custom vendor IDs, use
`-e 'GmsCore support' -OgmsCoreVendorGroupId=app.rvx` for each app. Other vendors can remain installed.

Verify the APK's signer and checksum using the [installation guide](README.md). Development builds are signed
with a different certificate; a release APK cannot update one in place.

## Known limitations

- Google sign-in can return to the login page after phone approval. Complete consent promptly. If it fails,
  check whether the account was added before starting a new sign-in.
- Both clients have registered with the messaging service. End-to-end delivery of a natural remote notification
  has not yet been confirmed. A connected status and media player notifications are not proof of remote delivery.
