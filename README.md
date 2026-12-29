<!-- Modified by lavin33, 2026-12-04 -->
# RVX GmsCore

An independent fork of [microG Services](https://github.com/microg/GmsCore) for Android clients patched to use
`app.rvx.android.gms`. It does not replace Google Play services or ReVanced GmsCore. This project distributes
only the companion, not YouTube, YouTube Music or a patch bundle.

**YouTube Music compatibility:** A production build configured for RVX GmsCore showed **Account action
required** instead of selecting the account. If Music already works with your current provider, keep it.
See the [release notes](RELEASE.md) for changes and known limitations.

## Choose one APK

| Edition | What it includes |
| --- | --- |
| **Lite** | Sign-in, cloud messaging, maps, Cast and QR/barcode scanning. Recommended for YouTube and Music. |
| **Full** | Everything in Lite, plus on-device face detection and document scanning. |

Choose **arm** for most phones and tablets, **intel** for x86 devices, or **universal** if unsure. ARM and Intel
packages each include their family's 32-bit and 64-bit libraries. The companion targets Android 10 and requires
Android 4.4 or newer. The patched applications have their own Android requirements.

Full and Lite share a package and signing key. They cannot be installed side by side. Use the same or a newer
version to change editions without removing the account. Do not uninstall to resolve a signature mismatch:
uninstalling deletes the companion's local accounts and registrations. Development builds use a different key.

## Connect a client

1. Verify the companion APK as described below, install it and open RVX GmsCore once.
2. When patching each app, enable **GmsCore support**. Set **GmsCore vendor group ID** to **RVX GmsCore**
   (`app.rvx`). Leave **Check GmsCore** enabled. The default **ReVanced MicroG** still uses `app.revanced`.
3. Install your patched app and sign in. If the account already exists in another GmsCore, sign in separately
   through RVX GmsCore. Accounts do not move between vendors.
4. Allow notifications in the client. In **RVX GmsCore → Cloud Messaging**, look for **Connected** and the client
   in the registered-app list. Registration alone does not confirm a notification has been delivered.

If the option is missing in your Manager, use a patch bundle that offers it. For the Morphe CLI, put these
arguments together for each app; the vendor ID is **not** the full package name:

```sh
-e 'GmsCore support' -OgmsCoreVendorGroupId=app.rvx
```

Already patched for another vendor? Installing this APK alone will not redirect the app. Repatch it with the
vendor above, retaining the client's signing key and package name to update in place. Keep your previous broker
if any other apps still use it. Root-mounted clients using system services do not need this companion.

## Using the dashboard

Open **RVX GmsCore** to see which clients use this provider. Tap a client to review local permissions or
messaging activity. A different provider means the client needs repatching, not another sign-in. Under
**Google Accounts**, choose an account to sign in again or review and remove local access. Older grants
may appear only after use. Removing local access does not revoke consent at Google.

To investigate a sign-in problem, tap the affected app under **Connected apps**. **Authentication across
all accounts** shows local cache activity and the last successful and failed online token renewals.
A cached token does not prove that the service still accepts it. Viewing the history does not request a
new token or sign you in. The diagnostic report includes only a summary, not the authentication timeline.

The history distinguishes a request blocked on this device, a token withheld by local policy, and a request
for consent from Google. **Trust Google for app permissions** is under **Google Accounts**. If you keep it
off, review each app's request separately. When a permission notification is blocked, use **Review pending
permission** on the app's page. Check the app, account and requested access before approving. If a permission
is unrecognized, decline unless you understand the access being requested.

The review shows how many requests are waiting and which one comes next. Retries of the same request
share a review. Different requests wait for a separate decision. A saved permission can cover one request
but not another. The history shows the type of access and, when known, how it differs from a saved
permission for that account. After a restart, the difference may be unknown until the app uses that
permission again. Matching local access does not replace consent from Google.

Check **Latest permission review** to see whether access was saved on this device. Receiving a token online
does not by itself mean that permission was saved. If a request expired, retry from the app. Signing out
clears local permissions for that sign-in, not other apps' access. An older approval that cannot be matched
safely may require a new confirmation.

If notifications are delayed, check **Battery and background access** and **Messaging diagnostics**.
A local test checks this companion's notification channel, not remote delivery or a client's channels.
Review **Export diagnostic report** before sharing. Do not share raw logs.

**Backup and restore** saves only update choices, messaging intervals and confirmation for new apps.
The file cannot transfer accounts, permissions or registration IDs. Other microG features remain in
**Advanced settings**. The optional permissions there are not all needed for YouTube or Music.

Official builds can check GitHub for stable updates daily on Android 5 and newer. Prereleases are optional.
Review the release notes and confirm installation yourself. On Android 4.4–6, save the verified APK first
and open it in your file manager. An unofficial build cannot update in place to the official signer.

## Verify an APK

Use the Android SDK's `apksigner verify --print-certs` on the downloaded APK. The **signer certificate SHA-256**
for both editions is:

```text
1220ca01285ebd7833c5a39ee0f661392f679e7f4f52bbbe54fc588c72413283
```

Use `sha256sum --ignore-missing -c SHA256SUMS` in the download directory to check the downloaded files.
The certificate identifies the signer; the checksums identify the exact files in a release.

## Build from source

Use JDK 17, Android SDK platform 35 and Build Tools 35.0.0. From the source root, build both unsigned editions:

```sh
./gradlew --no-daemon -PrvxRelease -PrvxNative=arm \
  :play-services-core:assembleMapboxUserRelease :play-services-core:assembleMapboxLiteRelease
```

Outputs are under `play-services-core/build/outputs/apk/{mapboxUser,mapboxLite}/release/`. Other profiles:
`intel`, `universal` and `split` (individual ABIs plus universal). On Linux, `just artifacts` collects all six
family and universal packages in a new `dist/unsigned` directory. Start with a clean source tree. No signing
key is required to build. Self-signed copies cannot update the official APKs.

Maintainers: sign on a separate trusted host with Android Build Tools on `PATH`. Keep the release keystore and
password file outside the source tree, build sandbox and release directory. Use `bash tools/sign-release.sh`
with the unsigned directory, keystore, password file and a **new** destination directory, in that order.
The script checks the pinned signer and package variants. It does not publish anything.

## Credits and license

Based on [microG 0.3.19.252432](https://github.com/microg/GmsCore/tree/v0.3.19.252432).
Copyright 2013–2025 microG Project Team. Modified by lavin33, 2026-12-04.
Licensed under the [Apache License 2.0](LICENSE). See [LICENSES](LICENSES) for additional notices and
[TRANSLATION.md](TRANSLATION.md) for upstream translation information.
