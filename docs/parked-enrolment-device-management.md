# Parked: enrolment and device management

Date: 2026-12-05. Lane: `lane/park-devices`. Decision: D-OWNER-PARK-DEVICES-01 in `DECISIONS.md`. Contract 1.70.0. No migration.

The owner's instruction: the SR, AMO and TSO apps sign in with a username and a password, and that is enough. App enrolment, device
approval and device codes do not suit the business now. They are switched off and kept, not deleted, because a later phase may use them.

## The switch

| | |
|---|---|
| Name | `ARON_DEVICE_MGMT_ENABLED` (environment variable of the api and the worker) |
| On | exactly `1` |
| Off (parked) | anything else, or not set. **This is the default.** |
| Where it is set for a deployed environment | `param deviceManagementEnabled` in `infra/params/<profile>.apps.bicepparam` (`infra/apps.bicep` turns it into the variable). It is `false` in every profile: dev, dev-lite, stage, stage-lite, prod and final. |
| Where the server reads it | `Settings.deviceManagement` (`backend/platform/.../Settings.kt`), once at start. The rest of the server asks only `ServerConfig.deviceManagement` (`backend/platform/.../DeviceManagement.kt`). |
| How the portal and the apps learn it | From the server, never from a build flag: `device_management` in `GET /v1/me` (portal) and in the login answer (apps). Absent or unreachable reads as parked. |

The older flag `ARON_MDM_ENABLED` is retired. MDM follows this one switch.

The backend tests run with the switch on (`backend/app/build.gradle.kts`), so the parked code keeps its whole test suite. The parked
behaviour has its own tests, which set the switch off themselves (listed at the end).

## What is parked

### Portal (web)

Hidden from every role's menu, and a direct address gives the portal's ordinary "not found" page inside the portal frame (the same
page a wrong id gives; like that one it is sent with HTTP status 200, because the admin pages stream behind a loading state):

| Page | Address | Menu row |
|---|---|---|
| Enrolment | `/admin/enrolment` | `cfg-enrolment` |
| Devices, device detail, replace device | `/admin/devices`, `/admin/devices/{id}`, `/admin/devices/{id}/replace` | `cfg-devices` |
| Device OTP (admin) | `/admin/device-otps` | `cfg-device-otps` |
| MDM: devices, policies, enrolment, alerts, activity | `/admin/mdm` and everything under it | `admin-mdm` |
| SR Device OTP (TSO) | `/device-otp` | `tso-device-otp` |

The pages, their views, the menu rows and the role rules are all still in the code. The list of parked pages is one file,
`web/src/lib/menu/parked.ts`; each parked folder has a small `layout.tsx` that answers not-found while the switch is off.
`web/src/lib/menu/nav-tree.ts` is not changed.

Not parked, and not touched: the authenticator (MFA) enrolment of portal users, loyalty programme enrolments, and Releases
(`/admin/releases` still opens; its "which version is on how many phones" figures are empty while parked, because they come from the device list).

### Server (backend)

These routes answer 404 `ERR_NOT_FOUND` in the ordinary problem format, with the detail "enrolment and device management are switched
off", before sign-in or any other check:

- `POST /v1/devices/enrol`, `POST /v1/devices/nonce`, `/v1/devices/me/policy`, `/v1/devices/me/status`, `/v1/devices/me/commands` and below
- `POST /v1/auth/bind-device`
- everything under `/v1/admin/devices`, `/v1/admin/enrolment-tokens`, `/v1/admin/device-otps`, `/v1/supervisor/device-otps`, `/v1/admin/mdm`

`PUT /v1/devices/me/push-token` is **not** parked: notifications keep working.

Sign-in of the field apps while parked:

- Username and password are enough, on any phone. No enrolment token, no device code, no approval.
- No refusal because of the phone: not "not enrolled", not "suspended", not "revoked", not "bound to four phones already".
- The three settings `cfg.device.require_enrolled`, `cfg.device.require_integrity` and `cfg.auth.bind_otp_required` read as off, whatever
  is stored. The stored values are not changed.
- Sales and other uploads from such a phone are stored as normal. They are not held and not flagged "device not enrolled".
- Everything else about sign-in is unchanged: lockout after wrong passwords, password rules, the forced change of a temporary
  password, token rotation, the rule that a field user has no portal login and a portal role cannot use a field app.

What the server still records while parked (it needs these to work, and none of them can lock anybody out):

- **The phone.** The first time a phone signs in with a correct password, the server writes a row for it in `app.device`, with no key
  and no enrolment token. Its `public_key_thumbprint` is `parked:<device uuid>` and its `attestation_summary` is `{"parked": true}`.
  Sync, token refresh and notifications are tied to a device row, so the row is required. A wrong password records nothing.
- **The user-to-phone link.** The user gets a row in `app.device_binding` with `bound_via = 'migration'`, without a code. It gives
  the phone its memo-number block, which keeps memo numbers of two phones of one user apart. A user has at most four live links. A fifth phone takes the place
  of the link that was made longest ago (that old row becomes `revoked`, with `unbound_at` set). So a user is never refused.
- The device identifier on the session and in the audit log, as before.

There are no background jobs for enrolment or device management in the worker, so nothing had to be stopped there.

Also off while parked, because they live under the parked routes: the lab exemption for one phone (the "Developer options allowed for
N days" grant used for cable testing), the Play Integrity check, the device policy and MDM commands.

### Apps (SR, AMO, TSO)

- First run and sign-in go straight from username and password to the home screen. The enrolment screen is not shown.
- The device-code (OTP) step after sign-in does not appear. It only ever appears when the server answers "a code is needed", and a parked server never does.
- TSO app: the "Device OTP" row in Settings and its screen are not there.
- Nothing is removed from the apps. The enrolment screen can still be reached from the sign-in screen, but only when the server itself
  answers "this phone is not enrolled", which a parked server never does.

The apps read the state from the server (`device_management` in the login answer) and keep it on the phone across sign-out. Before the
first sign-in, and with an older server, the app assumes parked. This is server-driven, not a build flag, so one app build works with
the switch off and on.

## A user who changes phone

He installs the app on the new phone and signs in with his username and password. That is all. The old phone is not blocked either.
His unsent sales on the old phone can still be sent from it.

## Bringing it back

Do these in order. Steps 1 and 2 are decisions; do not skip them, because phones that signed in while parked look "enrolled and
active" to the server once the switch is on.

1. **Decide what to do with the phones recorded while parked.** List them:

   ```sql
   SELECT d.id, d.device_uuid, d.flavour, d.status, d.enrolled_at
   FROM app.device d
   WHERE d.public_key_thumbprint LIKE 'parked:%';
   ```

   With the switch on and `cfg.device.require_enrolled` true, these phones cannot refresh their session, send sales with a signature or
   register for notifications, because they have no key. Their users must enrol them again (the enrolment replaces the row's key), or
   the rows are revoked from the Devices page once it is back. With `cfg.device.require_enrolled` false they keep working as they do now.

2. **Decide what to do with the links made without a code.** List them:

   ```sql
   SELECT b.id, b.user_id, b.device_id, b.bind_ordinal, b.status, b.bound_at
   FROM app.device_binding b
   JOIN app.device d ON d.id = b.device_id
   WHERE d.public_key_thumbprint LIKE 'parked:%';
   ```

   A live link means the user signs in on that phone without a device code even when `cfg.auth.bind_otp_required` is true. To make
   every such user ask his TSO for a code again, unbind those links from the Devices page (or ask the database lane for a script; do
   not delete rows, the memo-number blocks depend on them).

3. **Check the three stored settings** `cfg.device.require_enrolled`, `cfg.device.require_integrity` and `cfg.auth.bind_otp_required` in
   the config pages. They take effect again, as stored, the moment the switch is on.

4. **Turn the switch on.** In the profile file of the environment (`infra/params/<profile>.apps.bicepparam`) set
   `param deviceManagementEnabled = true`, update the check `test_device_management_is_parked_in_every_profile` in
   `infra/tests/check_infra.py` to name that profile as on, and deploy. The api and the worker restart with `ARON_DEVICE_MGMT_ENABLED=1`.
   For a local server, set `ARON_DEVICE_MGMT_ENABLED=1` in its environment.

5. **Nothing to deploy for the portal or the apps.** The portal shows the pages again on the next page load. Each app learns the new
   state at its next sign-in; a session that is already open keeps working and learns it when the user next signs in.

6. **Check.** Sign in to the portal as an admin: Enrolment, Devices, Device OTP and MDM are in the menu and open. `GET /v1/me` shows
   `"device_management": true`.

To park again, set the parameter back to `false` and deploy. Nothing else is needed.

## Where the code is

- Server: `backend/platform/.../DeviceManagement.kt` (the switch, the parked routes, the settings read as off), `Settings.kt`,
  `AuthGuard.kt`; `backend/auth/.../LoginService.kt`, `JdbiStores.kt` (`registerParked`), `DeviceBinding.kt` (`bindParked`),
  `AuthModule.kt`; `backend/notify/.../Push.kt`; `backend/sync/.../IngestService.kt`; `backend/app/.../Wiring.kt`, `Main.kt`.
- Portal: `web/src/lib/menu/parked.ts`, `device-management.ts`, `matrix.ts`, `menu.ts`, `landing.ts`; the five `layout.tsx` files.
- Apps: `android/core-session/.../SessionRepository.kt` (`deviceManagement()`), `SessionStore.kt`; `android/feature-auth/.../EnrolmentScreen.kt`
  (`opensOnEnrolment`); `android/app-tso/.../TsoDeviceOtpHost.kt`.
- Infra: `infra/apps.bicep` (`deviceManagementEnabled`), `infra/params/*.apps.bicepparam`.

## Tests for both states

- Server, parked: `DeviceManagementParkedTest`, `DeviceGateTest` (the parked case), `LoginParkedTest`, `DeviceManagementTest`.
  Server, on: every existing device, enrolment, bind, OTP and MDM test (the suite runs with the switch on), plus the "switched on" cases in the files above.
- Portal: `web/tests/parked-device-management.test.ts`, `web/e2e/parked-device-management.spec.ts` (both states). The mock API starts with
  the switch on so the existing page tests keep running; `POST /__mock/device-management {"on": false}` parks it.
- Apps: `EnrolmentGateParkedTest`, the three new cases in `SessionRepositoryTest`, one in `TsoApiTest`.
- Infra: `test_device_management_is_parked_in_every_profile`.
