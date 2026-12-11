# JasmineNG

[English](README.md) | [Русский](README.ru.md) | [Українська](README.uk.md)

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

## Інтеграція з Jimm.Online

- Підтримка TURN-сервера Jimm.Online для голосових дзвінків
- Передавання зображень, відео та голосових повідомлень через HTTP Upload Jimm.Online
- Голосові дзвінки працюють між такими клієнтами OSCAR/ICQ: Jimm (від Jimm.Online, не всі версії
  Jimm), JasmineNG і QipIM-Android

## Голосові дзвінки для акаунтів OSCAR/ICQ

Застосунок підтримує голосові дзвінки через OSCAR. Для дзвінка можна використовувати:

- TURN-сервер самого сервісу OSCAR (Jimm.Online)
- власний TURN-сервер
- STUN- і TURN-сервери акаунта Jabber, вибраного в налаштуваннях застосунку

Див. розділ **Голосові дзвінки OSCAR/ICQ** у налаштуваннях. Акаунт OSCAR/ICQ може мати й власне
налаштування: див. **Ретранслятор для дзвінків** у профілі акаунта.

## Передавання файлів для акаунтів OSCAR/ICQ

Під час надсилання файлу застосунок використовує:

1. сервер HTTP Upload, якщо його увімкнено для акаунта
2. інакше ARS Proxy, якщо його задано

Якщо немає ні того, ні іншого, надіслати файл не можна. Приймати файли все одно можна; якщо
відправник пропонує пряме передавання, застосунок спробує його, але, найімовірніше, безуспішно.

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

## Відмова від відповідальності

JasmineNG не пов’язаний з Mail.Ru Group, QIP і AOL, не схвалений і не спонсорується ними.

ICQ, AOL, QIP, Mail.Ru та всі інші назви продуктів, логотипи й бренди є торговельними марками або
зареєстрованими торговельними марками відповідних власників. Вони використовуються лише для
ідентифікації.

## Ліцензія

JasmineNG — вільна програма, що поширюється за ліцензією
[GNU General Public License v3](LICENSE).
