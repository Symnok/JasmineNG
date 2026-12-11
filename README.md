# JasmineNG

[English](README.md) | [Русский](README.ru.md) | [Українська](README.uk.md)

JasmineNG is a Jabber/XMPP and OSCAR/ICQ compatible client for Android, based on
[JasmineIM](https://github.com/Symnok/JasmineIM).

Built-in ICQ server presets: KICQ, Mandarin, Jimm.Online, logon.chat and NINA. You can also enter
your own server.

ICQ messages can be encrypted end-to-end: see [ENCRYPTION.md](ENCRYPTION.md).

## Changes compared to JasmineIM, (port from QipIM-Android, https://github.com/Symnok/QipIM-Android)

- Bug fixes
- OMEMO support for Jabber
- Voice calls for Jabber
- Voice calls for OSCAR/ICQ (with JasmineNG, QipIM and Jimm)
- File transfer for Jabber
- File transfer for OSCAR/ICQ using ARS Proxy
- File transfer for OSCAR using the Open OSCAR File Upload API (supported by Jimm.Online)
- Additional options in the contact context menu for requesting and granting authorization and
  presence status
- Additional settings for automatically accepting authorization and presence requests
- Account names: give an account your own name, shown on the main screen
- The password can be up to 16 digits
- Backup and restore of accounts and settings
- Deleting OSCAR/ICQ messages and their files from the phone, and files you sent from the upload server

## Integration with Jimm.Online

- Support for the Jimm.Online TURN server for voice calls
- Support for image, video and voice message transfer using Jimm.Online HTTP Upload
- Voice calls work between the following OSCAR/ICQ clients: Jimm (the one from Jimm.Online, not all
  Jimm versions), JasmineNG and QipIM-Android
- Deleting files you sent from the Jimm.Online server

## Voice calls for OSCAR/ICQ accounts

The app supports OSCAR-based voice calls. A call can use one of the following:

- the TURN server of the OSCAR service itself (Jimm.Online)
- your own TURN server
- the STUN and TURN servers of a Jabber account selected in the app's settings

See **OSCAR/ICQ Voice Calls** in the settings. An OSCAR/ICQ account can also have its own setting:
see **Relay for voice calls** in the account's profile.

## File transfer for OSCAR/ICQ accounts

When you send a file, the app uses:

1. the HTTP Upload server, if it is enabled for the account
2. otherwise the ARS Proxy, if one is set

Without either of them files cannot be sent. Files can still be received; if the sender offers a
direct transfer, the app tries it, but it will most likely fail.

## Deleting messages and files in OSCAR/ICQ chats

Long-press a message in the chat or in the full history and choose **Delete message**.

- The message is deleted from this phone only; the other person still has it.
- The attached file is deleted too, if it was received or is the app's own copy of a sent one. Your
  original file is not touched.
- For a file you sent through the HTTP Upload server, tick **Delete from the server too** to delete
  it there for both people. If the server cannot be reached or refuses, nothing is deleted. A copy
  the other person has already downloaded stays with them.

## Building

You need JDK 21 and the Android SDK.

```
gradlew assembleDebug
```

`gradlew assembleRelease` builds the release installer and raises the version in `version.txt`.
The APKs are copied to `builds/`.

## Credits

- **Ivan Kudryakov (Telegram: @ivansuper)**: author of the original Jasmine IM
- **Alexandr Melnikov ([@ALEXGREENCH](https://github.com/ALEXGREENCH))**: revived and updated Jasmine IM,
  [ALEXGREENCH/JasmineIM](https://github.com/ALEXGREENCH/JasmineIM)

## This version

- **Symnok ([@Symnok](https://github.com/Symnok))**: JasmineNG, and the version of Jasmine IM it is
  based on, [Symnok/JasmineIM](https://github.com/Symnok/JasmineIM) and the version of QipIM it is based on 
  [Symnok/QipIM-Android](https://github.com/Symnok/QipIM-Android)

## Disclaimer

JasmineNG is not affiliated with, endorsed by or sponsored by Mail.Ru Group, QIP or AOL.

ICQ, AOL, QIP, Mail.Ru and all other product names, logos and brands are trademarks or registered
trademarks of their respective owners. They are used for identification purposes only.

## License

JasmineNG is free software, released under the [GNU General Public License v3](LICENSE).
