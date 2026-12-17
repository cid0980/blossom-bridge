# Accessibility source review

This is a source review and test plan, not a completed TalkBack or device audit. Phone, keyboard, display-size and screen-reader results remain unverified.

## Reviewed in source
- Sender names can include distinct text markers and colors; markers do not depend on color alone. Contrast tests cover the marker colors on the chat background and the optional high-contrast message-bubble endpoints.
- The main menu, attachment, send, input and first-new-reply controls have 48 dp minimum dimensions. The Together progress header is clickable and has a 48 dp minimum height and an expand/collapse description.
- Settings rows have 52 or 60 dp minimum heights; switches report their state. Local Activity search has an accessibility label.
- Reply animation is suppressed when touch exploration is active. Manual checks must confirm reading order and dynamic announcements.

## Known limitations and required checks
- Other controls still have 36–44 dp dimensions in source, including some message, quote, dialog and task-card icons. A complete touch-target audit and remediation is not finished; neighboring hit areas must be checked for overlap on a real phone.
- Run TalkBack through each chat, Together, settings, notification actions and task cards. Verify focus order, state announcements, non-color sender recognition and edited/read status.
- Check 200% system font scale, narrow screens, dark and light themes, display magnification, hardware keyboard, and visible focus. Confirm controls wrap without clipping or covering messages.
- Measure real rendered contrast, including gradients, images, links, status text, muted labels and dialogs. Endpoint tests alone do not prove all rendered combinations meet contrast requirements.
- Record device model, Android version, accessibility settings and pass/fail results in the phone smoke checklist. Never claim a phone or TalkBack test based only on source inspection.
