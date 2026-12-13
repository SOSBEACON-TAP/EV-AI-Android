# Sign in with Google on the phone: one-time setup

EV uses Google's on-device sign-in, so the app holds no password, no secret and no key. Google recognises the app by its
**package name** and **signing certificate**. Add them once in the same Google Cloud project you made for the Windows app (EV AI).

1. Google Cloud console, project **EV AI**, **Google Auth Platform**, **Clients**, **Create client**.
2. Application type: **Android**. Name: `EV AI Android`.
3. Package name: `com.sosbeacon.evai`
4. SHA-1 certificate fingerprint: `57:49:01:9D:C0:66:6E:1B:9F:10:DE:7D:C8:4F:EC:0D:50:3B:31:DB`
   (this is the fingerprint of `android/app/ev-debug.keystore`, which every build is signed with).
5. Create. No code or key needs to be copied anywhere.
6. Data access: the scopes `gmail.send`, `calendar.events` and `contacts.readonly` should already be listed (they are used by the Windows app).
7. While the app is in **Testing**, add your Google account under **Audience, Test users**. Unverified apps show "Google hasn't verified this app":
   choose **Advanced**, then **Go to EV AI**.

Then in the app: **Settings, Google account, Sign in with Google**.

Check: if sign-in says "10:" or "Developer console is not set up correctly", the package name or SHA-1 above does not match the client.
