<!-- Modified by lavin33, 2026-12-04 -->
# RVX GmsCore 0.3.19.252432-rvx.2 (unreleased)

Optional companion based on microG 0.3.19.252432. Android package `app.rvx.android.gms`, version code
`252432384`. Install **one** APK. No YouTube or YouTube Music APK is included.

## Changes since r1

- The dashboard shows which apps use RVX GmsCore and which are configured for another provider. Tap an app
  to review its local account access, notification settings and messaging activity.
- Sign in again, refresh account information or revoke local access without reinstalling the companion.
  Revoking local access does not withdraw Google-side consent or clear credentials already held by an app.
- Messaging diagnostics show recent connection changes, dispatch failures and background restrictions.
  Reconnect manually or test a local notification. A local test does not check remote delivery.
  Companion service registration errors are shown separately from client registration failures. The companion
  waits at least a day before retrying a rejected app certification scope, even after a restart.
  YouTube and Music can still register. Registration alone does not confirm that remote notifications arrive.
- Check for updates and review release notes before installing. Official builds offer daily checks on
  Android 5 and newer. Prerelease notifications are optional.
- Preview a diagnostic report before sharing, or save and restore update and messaging preferences.
  Backups exclude accounts, app grants and device registration.

- Apps patched for RVX can find the companion's account, configuration and Cast controller services.
- Expired credentials and permission requests are distinguished from connectivity errors. Cached account
  responses preserve known grants. Disconnecting locally no longer counts as successful remote revocation.
- Tap a connected app to see when it last renewed a token online and why a request failed.
  Cache hits are separate from online renewals. An unrelated app signing in no longer clears a repair warning.
- Permission requests show the installed app and report cancellation if authorization fails. Temporary
  service failures do not ask you to sign in again.
- Apps registering for notifications can use an already completed device registration. Registration failures
  no longer leave apps waiting indefinitely for a reply.
- Reconnecting keeps separate records of received messages. The app message counter no longer counts messages
  with no eligible receiver as delivered. A dispatch attempt is not proof that Android showed a notification.

These changes do not authorize playback of media refused by the service.

## Choose an edition

- **Lite** keeps account sign-in, messaging and QR/barcode scanning without the face and document scan models.
- **Full** adds face detection and document scanning. Switch editions by installing over the existing app.
- Choose **arm** for most Android phones, **intel** for x86 devices, or **universal** for all four ABIs.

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
