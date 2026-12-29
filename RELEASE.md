<!-- Modified by lavin33, 2026-12-04 -->
# RVX GmsCore 0.3.19.252432-rvx.2

**This companion is optional.** ReVanced GmsCore remains the default for RVX patches. If your current setup
works, you do not need to switch. Installing RVX GmsCore does not redirect apps or transfer accounts.

[Downloads][downloads] · [Installation guide][guide] · [Checksums][sums]

**YouTube Music:** A production build configured for RVX GmsCore showed **Account action required** and
**Tap to sign in** instead of selecting the account. Authorization on that build remains unresolved.
A successful sign-in with another GmsCore provider does not grant access here.

## Changes since RVX.1

- Open **Connected apps** to see which apps use this companion, review their local permissions and
  check when each app last received a token online. A cached token is not a new sign-in.
- If an app needs permission and its notification did not appear, open **Review pending permission**
  on the app’s page. Retries no longer replace a review while you are deciding. Different requests
  wait for separate decisions, even when they come from the same app.
- The review shows how many requests are waiting, which one comes next and, when known, how it differs
  from a saved permission. Check **Latest permission review** to see whether access was saved.
  Decline unverified permissions unless you understand the requested access.
- Apps can reuse an approved permission when renewing a token for the same access. A different account,
  app identity or permission set can require another review. Google may still require consent.
- Under **Google Accounts**, sign in again, refresh account information or remove an app’s local access
  without reinstalling. Removing local access does not revoke consent at Google.
- Messaging diagnostics distinguish connection problems, registration failures and background restrictions.
  Reconnect or test a local notification. Failed internal registrations no longer trigger constant retries.
- Check for updates, read release notes and verify downloads before installing. Official builds support
  daily checks on Android 5 and newer. Prerelease notifications are optional.
- Preview a diagnostic report before sharing. Back up update and messaging preferences without copying
  accounts, permissions or device registrations.

## Choose one APK

- **Lite** is recommended for YouTube and YouTube Music. It includes sign-in, messaging and QR/barcode scanning.
- **Full** adds on-device face detection and document scanning.
- Choose **arm** for most phones and tablets, **intel** for x86 devices or **universal** if unsure.
  ARM and Intel downloads each include 32-bit and 64-bit libraries.

**Upgrading from the official RVX.1 release?** Install the new APK over your existing copy. Full and Lite
share a package and signer. Development builds use a different signer. Do not uninstall to resolve a signature
mismatch: uninstalling removes local accounts and registrations.

**New installation?** Verify the APK, install it and open RVX GmsCore once. Patch each client with
**GmsCore support → GmsCore vendor group ID → RVX GmsCore** (`app.rvx`). With the Morphe CLI, use
`-e 'GmsCore support' -OgmsCoreVendorGroupId=app.rvx`. Sign in separately and allow notifications in the client.
Keep your previous provider installed if other apps use it.

## Other known limitations

- Google sign-in can return to the login page after phone approval. Check whether the account was added
  before starting another sign-in.
- Apps may still ask about battery optimization. This is separate from account authorization.
- End-to-end delivery of a natural remote notification has not been confirmed. Registration, a connected
  status and media player notifications do not prove delivery.
- A request for the last known location can wait for a permission prompt if the companion lacks location
  access. Android may not show the prompt while the companion is in the background.
- This update does not authorize playback of media refused by the service.

Based on [microG Services 0.3.19.252432][upstream]. Package: `app.rvx.android.gms` · version code: `252432384`.
No YouTube or YouTube Music APKs are included.

Signer certificate SHA-256 (`apksigner verify --print-certs`):

```
1220ca01285ebd7833c5a39ee0f661392f679e7f4f52bbbe54fc588c72413283
```

[downloads]: https://github.com/lavinhoque33/rvx-gmscore/releases/tag/v0.3.19.252432-r2
[guide]: https://github.com/lavinhoque33/rvx-gmscore/blob/v0.3.19.252432-r2/README.md
[sums]: https://github.com/lavinhoque33/rvx-gmscore/releases/download/v0.3.19.252432-r2/SHA256SUMS
[upstream]: https://github.com/microg/GmsCore/releases/tag/v0.3.19.252432
