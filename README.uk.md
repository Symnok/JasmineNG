# JasmineNG

[English](README.md) | [Русский](README.ru.md) | [Українська](README.uk.md) | [עברית](README.he.md)

JasmineNG — клієнт для Android, сумісний з Jabber/XMPP та OSCAR/ICQ, створений на основі
[JasmineIM](https://github.com/Symnok/JasmineIM).

Вбудовані налаштування ICQ-серверів: KICQ, Mandarin, Jimm.Online, logon.chat і NINA. Можна вказати
і власний сервер.

Повідомлення ICQ можна захистити наскрізним шифруванням: див. [ENCRYPTION.md](ENCRYPTION.md)
(англійською).

## Відмінності від JasmineIM (port from QipIM-Android, https://github.com/Symnok/QipIM-Android)

- Виправлено помилки
- Підтримка OMEMO у Jabber
- Голосові дзвінки у Jabber
- Голосові дзвінки в OSCAR/ICQ (з JasmineNG, QipIM та Jimm)
- Передавання файлів у Jabber
- Передавання файлів в OSCAR/ICQ через ARS Proxy
- Передавання файлів в OSCAR через Open OSCAR File Upload API (підтримується Jimm.Online)
- Додаткові пункти в контекстному меню контакту для запиту й надання авторизації та статусу
  присутності
- Додаткові налаштування автоматичного прийняття запитів авторизації та статусу присутності
- Назви акаунтів: акаунту можна дати власну назву, яку видно на головному екрані
- Пароль може бути завдовжки до 16 символів
- Резервне копіювання та відновлення акаунтів і налаштувань

## Збирання

Потрібні JDK 21 та Android SDK.

```
gradlew assembleDebug
```

`gradlew assembleRelease` збирає інсталяційний файл і збільшує номер версії у `version.txt`.
Файли APK копіюються до `builds/`.

## Автори

- **Іван Кудряков (Telegram: @ivansuper)**: автор оригінальної Jasmine IM
- **Олександр Мельников ([@ALEXGREENCH](https://github.com/ALEXGREENCH))**: відродив та оновив
  Jasmine IM, [ALEXGREENCH/JasmineIM](https://github.com/ALEXGREENCH/JasmineIM)

## Ця версія

- **Symnok ([@Symnok](https://github.com/Symnok))**: JasmineNG та версія Jasmine IM, на якій вона
  заснована, [Symnok/JasmineIM](https://github.com/Symnok/JasmineIM) та версія QipIM, на якій вона
  заснована, [Symnok/QipIM-Android](https://github.com/Symnok/QipIM-Android)

## Ліцензія

JasmineNG — вільна програма, що поширюється за ліцензією
[GNU General Public License v3](LICENSE).
