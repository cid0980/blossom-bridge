# Installing Blossom Bridge on your devices

The web app works in any current browser. Installing it gives it its own icon and
window. Sign-in uses a **passkey**: Face ID, Touch ID, or your device's screen lock.
There is no password to type or leak.

Replace `https://YOUR-APP-ADDRESS` below with the address from your deployment
(see `DEPLOY.md`). Passkeys only work on that exact address over HTTPS (or on
`http://localhost` while testing on the same computer).

## iPhone (Safari)

1. Open `https://YOUR-APP-ADDRESS` in **Safari**.
2. First time only: enter the one-time setup code you created
   privately during deployment, tap **Create passkey**, then approve with Face ID. The passkey is saved in
   your iCloud Keychain, so your other Apple devices can use it too.
3. Tap the **Share** button, then **Add to Home Screen**, then **Add**.
4. Open it from the Home Screen icon. Later sign-ins: tap **Sign in with passkey** and use Face ID.

Notes:
- iCloud Keychain must be on (Settings > [your name] > iCloud > Passwords and Keychain)
  for passkeys to sync between devices.
- The app checks for new messages while it is open. iOS pauses web apps in the
  background, so you won't get alerts while it's closed (push notifications are a
  possible later step).

## macOS

- **Safari:** open the address, sign in, then **File > Add to Dock**.
- **Chrome or Edge:** open the address, sign in, then click the install icon at the
  right of the address bar (or menu > **Cast, save and share > Install page as app**).
- Your iCloud Keychain passkey from the iPhone works in Safari. In Chrome you can
  use it by choosing "Use a phone or tablet" and scanning the QR code with your
  iPhone, or add a separate passkey for this Mac: **Settings** > **Add a passkey on this device**.

## Ubuntu

- **Chrome or Chromium:** open the address, then use the install icon in the address
  bar. **Firefox** works in a normal tab, but can't install web apps.
- Linux has no built-in passkey store that syncs with Apple. Sign in with
  **"Use a phone or tablet"** and scan the QR code with your iPhone (Bluetooth must
  be on for both), or use a hardware security key. Once signed in, you can add this
  device's own passkey with **Settings** > **Add a passkey on this device**, if your
  browser supports it.

## Lost devices

- On another signed-in device, open **Settings**: tap **Remove** next to the lost
  device's passkey, then **Sign out everywhere**. (Your only passkey can't be removed.)
- If you lose every passkey, follow the recovery steps in `DEPLOY.md`: set a new
  one-time setup code privately with Wrangler and register again.
