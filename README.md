# Jasmine IM

Jasmine IM is an ICQ client for Android. It also supports Jabber (XMPP) and Mail.ru Agent accounts.

Built-in ICQ server presets: KICQ, Mandarin, Jimm.Online, logon.chat and NINA. You can also enter
your own server.

ICQ messages can be encrypted end-to-end: see [ENCRYPTION.md](ENCRYPTION.md).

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

- **Symnok ([@Symnok](https://github.com/Symnok))**: this version,
  [Symnok/JasmineIM](https://github.com/Symnok/JasmineIM)

## License

Jasmine IM is free software, released under the [GNU General Public License v3](LICENSE).
