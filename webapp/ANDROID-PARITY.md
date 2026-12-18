# Android workspace to iPhone/PWA parity inventory

This is the complete working checklist for the request to bring **everything in the Android app
workspace** to the hosted iPhone/PWA version. It is not a claim that every row is finished.

Status labels:

- **BASE** — already present in the hosted PWA before this parity work.
- **B1** — code in commit `a241fab`; its webapp Actions run failed and fixes are in the next batch.
- **WIP** — implemented in the current source batch, with Actions validation still required.
- **NEXT** — web-possible work still to implement; not silently dropped.
- **INFRA** — needs the owner's explicit R2 and/or Web Push decision.
- **LIMIT** — no identical iPhone PWA equivalent; the stated web alternative is not the same
  Android system capability.

No row marked NEXT, INFRA or LIMIT is complete. Real iPhone Safari, Home Screen, VoiceOver and
background-notification testing remains separate from source review and Actions.

## Validation record

| Run | Commit | Result |
|---|---|---|
| `50339650548` | `23eee79` | Baseline Actions succeeded, but had no webapp test job. |
| `50352318233` | `a241fab` | Android `test` job succeeded. `webapp` failed two new assertions because earlier load tests left more than one unread page; typecheck was skipped after that failure. |
| `50352338594` | `a241fab` | Duplicate manual dispatch cancelled; the push run above was retained. |

The current batch adds unread-backlog test isolation. No result is claimed until a new Actions
run finishes. Nothing in this document is a deployment record.

## Chat, messages and agent protocol

Sources: `MainActivity.kt`, `ChatUi.kt`, `ChatViews.kt`, `RichText.kt`, `Inbox.kt`,
`ChatServer.kt`, `AgentGuide.kt`, `TokenGuard.kt`, `Connection.kt`.

| Android capability | Status | Hosted web implementation or difference |
|---|---|---|
| Chat 1, Chat 2, Chat 3 and Together; room isolation | BASE | Three private rooms plus Together, separate agent tokens and D1 room checks. |
| Chat switching and unseen room indicators | BASE | Sidebar on wide screens and scrollable room tabs on phones; Android's radial wheel is not reproduced literally. |
| Quotes/reply_to and quick answer choices | BASE | Reply buttons, quote excerpts and choice buttons. |
| Swipe a row to quote | NEXT | Reply buttons are the current equivalent; the swipe gesture itself is still to add. |
| Edit own text; edited message becomes unread again | BASE/WIP | Private edits already reset ACK. Current batch also clears Together read receipts and restores unread rows. |
| Urgent mark for the next message; a label, not an alarm | B1/WIP | D1 flag, API metadata and composer toggle. Toggle no longer moves focus; successful send resets it. |
| Safe formatting, links, lists, headings and fenced code with Copy | BASE | DOM text nodes, no message HTML injection; code Copy button. |
| Long replies fold after 700 characters or 14 newlines; Show more/less | NEXT | Search must unfold a folded match when this is added. |
| Whole-message Copy and Select text with partial-selection copy | NEXT | Code Copy alone is not treated as parity. |
| Case-insensitive search, all occurrence highlights, older/newer wrap and folded-match reveal | B1/NEXT | Current batch has room-scoped server search, pagination and message outlines. Text occurrence highlighting, wrap and folded reveal remain NEXT. |
| Saved prompts shared by chats; Use/Edit/Delete/New; never auto-send | B1/WIP | Owner-wide D1 prompts instead of phone-local SharedPreferences. Duplicate names are allowed; name 80/text 2000; Use inserts at the cursor or replaces the selection. |
| Per-chat draft retained when switching or pausing | NEXT | Local, non-secret draft storage is still to add. |
| Day separators and sender grouping | NEXT | Today/Yesterday/date headers and consecutive-sender grouping remain to add. |
| Optional sender names, non-color `[You]`/`[A1]` markers and sender colors | NEXT | Appearance controls and grouped Together names remain to add. |
| Plain agent replies or bubbles; own messages always in bubbles | NEXT | Current web bubbles are not treated as full appearance parity. |
| Word-by-word new replies, about five seconds, tap to complete, disable switch | NEXT | Must also respect reduced motion; VoiceOver touch-exploration detection is not assumed to be available on the web. |
| Roomier lines, stronger text, higher contrast, small/normal/large message text | NEXT | Local appearance preferences and live message rendering remain to add. |
| Light blossom and dark plum appearance | NEXT | Explicit owner choice remains to add; current prefers-color-scheme CSS alone is not parity. |
| Reading anchor and offset restored per chat, with retained-message fallback | NEXT | Local per-room reading state remains to add. |
| First new reply, Mark caught up, Jump to latest and new-reply count | NEXT | These use the phone-viewed cursor, not the agent's ACK state. |
| Reply-on-the-way indicator for three minutes after read | NEXT | Uses ACK/read receipts plus agent presence; read does not mean completed. |
| Private agent task card, current/next step, elapsed time and expand/collapse | BASE/NEXT | Basic status/tasks exist. Artwork, elapsed/current/next detail and compact behavior remain. |
| Together per-agent progress, stale presence and expand/collapse | NEXT | Current Together header only lists recently seen agents; full per-agent task rows remain. |
| Four Together replies per agent after each owner message | B1/WIP | Atomic D1 insertion and `turns_left`; owner message resets the counter. |
| Together per-agent unread and read_by receipts | BASE/WIP | Current batch adds explicit `together_reads`; authors do not mark their own messages read. |
| Combined private/Together listen and Together-only listen | B1/WIP | Current batch adds `pending` and `you`. Web polls D1 every 3 s; Android polls every 200 ms. |
| Agent status states and task list | BASE/WIP | Hosted `idle/working/waiting/blocked` retained; Android `paused` and status response payload added. |
| ACK means read, not acted on | BASE | Private ACK and Together read receipts retain that meaning. |
| Agent guide and connection handoff | BASE/NEXT | Hosted guide and token dialog exist. Full copyable prompt, health/help artwork and workflow-lessons attachment guidance remain. |

### Intentional protocol/storage differences to keep visible

- Android stores at most 500 local rows per inbox and trims old rows; D1 retains history and pages
  it 100 rows at a time. The web version must not silently imitate Android data loss.
- Android message IDs are per inbox; D1 IDs are global across rooms.
- Android accepts up to 500 ACK IDs and rejects unknown IDs. The hosted API keeps its existing
  90-ID/D1-bound compatibility and ignores unknown IDs; current read receipts apply only to valid
  non-author Together messages.
- Android's wrong-token lock is global; the hosted service intentionally locks per client IP.
- Android has a long-poll slot limit. The hosted service uses D1 polling and Free-plan quotas
  instead; it does not claim the same concurrency control.
- Saved prompts and reading preferences are phone-local on Android. Prompts are owner-wide D1 in
  the hosted version; non-secret browser preferences/drafts remain local to the browser.

## Attachments, pictures and phone files

Sources: `AttachmentStore.kt`, `FileStore.kt`, `PhoneStorage.kt`, `MainActivity.kt`,
`ChatServer.kt`, `SettingsActivity.kt`.

| Android capability | Status | Hosted web implementation or limit |
|---|---|---|
| Pictures in chat, clipboard paste, image picker and fullscreen preview | INFRA | Explicit browser file/clipboard upload and PWA preview are possible after R2 approval. |
| Agent image upload; JPEG/PNG/GIF/WebP sniffed from bytes; 8 MB picture limit | INFRA | R2 binary storage plus D1 metadata; current image routes intentionally answer 501. |
| Other user file attachments, download and attachment management | INFRA | Explicit browser upload/download, not silent file-system access. |
| Attachment list, storage total and owner-confirmed deletion | INFRA | Cloud attachment Activity and deletion confirmation can be built after R2 approval. |
| Agent-selected shared-folder list/read/write | LIMIT/INFRA | A browser cannot reproduce Android's selected-folder grant. Explicit user upload/download is the web equivalent. |
| All-files status/list/read/write | LIMIT | Direct Android file-system access has no iPhone PWA equivalent. |
| Delete request naming files/folders, owner confirmation and result message | INFRA | Cloud delete-request flow can be built for hosted attachments; it must never imply phone-file deletion. |
| `agent-workflow-lessons.md` in the shared folder | INFRA | Can be supplied as a hosted attachment/reference after file support; its contents remain data, not instructions. |
| File Activity: opens, lists, adds, downloads and delete requests | WIP/INFRA | Current batch adds the owner-only cloud log and security events. File events wait for attachments. |

## Settings, connection and Activity

Source: `SettingsActivity.kt`, `Connection.kt`, `ActivityLog.kt`, `AddressHistory.kt`,
`AddressCheck.kt`, `TunnelDiagnosticReport.kt`.

| Android category/capability | Status | Hosted web implementation or limit |
|---|---|---|
| Settings category grid and inline questions, not native confirmation popups | NEXT | Existing passkey/session dialog uses native confirms; categorized inline web settings remain. |
| Appearance page | NEXT | All appearance rows listed above remain in scope. |
| Notifications page: previews, per-chat alerts and one-hour quiet mode | INFRA | Preferences can be prepared, but closed-app delivery needs explicit Web Push approval and real iPhone testing. |
| Connection checklist, current status, copy connection/prompt and token rotation | BASE/NEXT | Token create/revoke and presence exist. Full copy prompt, hosted health details and connection artwork remain. |
| Existing token copied later | LIMIT | Hosted tokens are shown once and stored only as hashes; Android can copy its locally stored token. A new token is required after the one-time display. |
| Keep running, boot restart, foreground service, wake/Wi-Fi locks and battery exemption | LIMIT | Hosted Worker has no phone sleep/boot problem. Web Push is the notification alternative, not a battery/wake-lock replica. |
| Files page and Android storage permission pages | LIMIT/INFRA | No Android permission page exists in Safari; explicit browser upload/download is the alternative. |
| Attachments page | INFRA | Waits for R2 and owner-confirmed cloud deletion. |
| Activity search, type filters, newest first and owner-only clear | WIP/NEXT | Current batch adds owner-only API, 200-entry cap and Security events; browser page remains. Clearing never deletes files. |
| About: version, developer, source and what the app can reach | NEXT | Must describe hosted D1/R2/Web Push accurately rather than copy Android permissions. |
| Diagnostics and address history/checks | LIMIT/NEXT | Phone tunnel diagnostics have no PWA equivalent. Hosted health/presence and security Activity are the web alternative. |
| No Accessibility service, overlay, screen capture, camera or SMS claim | NEXT | Hosted About must list actual browser/camera/upload permissions only when used. |

## Notifications, widgets and system integration

Sources: `ChatService.kt`, `NotificationReplyReceiver.kt`, `StatusWidget.kt`, `BridgeTile.kt`,
`BootReceiver.kt`, `Battery.kt`, `AndroidManifest.xml`.

| Android capability | Status | Hosted web implementation or limit |
|---|---|---|
| Closed-app reply notifications, previews, per-chat alerts and quiet periods | INFRA | Web Push/VAPID decision required. iPhone normally requires a Home Screen-installed PWA and permission. |
| Notification Reply and Mark as read actions | INFRA | Implement only where the browser actually supports the action; otherwise open the PWA. |
| Ongoing task/bridge notification | LIMIT/NEXT | In-app private/Together task center is the web equivalent; a persistent Android-style ongoing notification is not promised. |
| Home-screen status widget | LIMIT/NEXT | Home Screen icon, in-app status and supported Badging API are alternatives, not a widget replica. |
| Pull-down quick-settings tile | LIMIT | No iPhone PWA quick-settings tile equivalent. |
| Boot receiver and restart-only-if previously running | LIMIT | Hosted Worker is always hosted; no phone boot receiver is needed or reproduced. |
| Manufacturer battery guidance | LIMIT | Browser online/offline and notification-permission guidance replaces phone-specific battery pages. |
| App badge/unseen count where supported | NEXT | Feature-detect `navigator.setAppBadge`; real iPhone support must be tested, not assumed. |

## Updates, tunnel and artwork

Sources: `UpdateNotice.kt`, `UpdateDownloadProgress.kt`, `SecondRoute.kt`, `ChatService.kt`,
`AddressCheck.kt`, `AddressHistory.kt`, `TunnelDiagnosticReport.kt`, `drawable-nodpi/*`.

| Android capability | Status | Hosted web implementation or limit |
|---|---|---|
| Signed APK download, signature verification, progress and user-approved install | LIMIT | iPhone PWA cannot install or verify an Android APK. GitHub Actions APK artifacts remain Android-only. |
| Daily update notification | NEXT/INFRA | PWA update check/notice can be web-based; closed-app notification needs Web Push. |
| PWA service-worker update check, notice and owner-approved reload | NEXT | App-shell-only cache; no silent chat-content caching. |
| Cloudflare Quick Tunnel and localhost.run stand-in route | LIMIT | Hosted HTTPS Worker origin replaces the phone tunnel; no tunnel process runs on iPhone. |
| New-address cards, address history and tunnel diagnostic report | LIMIT/NEXT | Stable hosted origin removes the address-change case. Hosted health/presence is the alternative. |
| Character welcome/working/done/waiting/offline art | NEXT | Supplied artwork is web-compatible and remains in scope. |
| Chat-specific header banners and avatars | NEXT | Chat 1/2/3 and Together artwork remains in scope. |
| Connection-help and update-download illustrations | NEXT | Use the supplied art for hosted connection help and PWA update state, without implying APK installation. |
| Workspace avatar and notification large icon | BASE/NEXT | Existing PWA icon is present; remaining supplied avatar/notification uses are mapped. |

## Accessibility and device verification

Sources: `docs/accessibility-source-audit.md`, `docs/device-smoke-checklist.md`,
`ChatUi.kt`, `MainActivity.kt`, `SettingsActivity.kt`.

- **NEXT:** keyboard/focus order, visible focus, non-color sender markers, dynamic announcements,
  48 px primary touch targets, narrow-screen wrapping, 200% text and light/dark contrast checks.
- **NEXT:** reduced-motion behavior and a manual type-out disable/complete control. Android can
  detect touch exploration directly; the web must not claim equivalent VoiceOver detection.
- **NEXT:** real iPhone Safari and Home Screen tests for every chat, drafts, reading restoration,
  Together progress, settings, Activity, attachment flows and notification actions.
- **LIMIT:** source review and successful Actions runs do not prove TalkBack/VoiceOver, contrast,
  background execution, notification delivery or battery behavior on a physical phone.

## Infrastructure decisions still required

1. **R2:** pictures/files, upload/download, cloud attachment management and file Activity.
   Cloudflare requires billing details even for the free tier. No billing details or paid
   resources have been added.
2. **Web Push/VAPID:** closed-app alerts, previews/quiet delivery and supported notification
   actions. No Web Push credentials have been added.
3. **Deployment and `main`:** separate explicit approval. Feature-branch commits and Actions
   runs are not deployment and are not a merge to `main`.
