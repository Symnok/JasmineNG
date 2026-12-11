# JasmineNG

[English](README.md) | [Русский](README.ru.md) | [Українська](README.uk.md)

JasmineNG — клиент для Android, совместимый с Jabber/XMPP и OSCAR/ICQ, созданный на основе
[JasmineIM](https://github.com/Symnok/JasmineIM).

Встроенные настройки ICQ-серверов: KICQ, Mandarin, Jimm.Online, logon.chat и NINA. Можно указать
и свой сервер.

Сообщения ICQ можно защитить сквозным шифрованием: см. [ENCRYPTION.md](ENCRYPTION.md) (на английском).

## Отличия от JasmineIM (port from QipIM-Android, https://github.com/Symnok/QipIM-Android)

- Исправлены ошибки
- Поддержка OMEMO в Jabber
- Голосовые звонки в Jabber
- Голосовые звонки в OSCAR/ICQ (с JasmineNG, QipIM и Jimm)
- Передача файлов в Jabber
- Передача файлов в OSCAR/ICQ через ARS Proxy
- Передача файлов в OSCAR через Open OSCAR File Upload API (поддерживается Jimm.Online)
- Дополнительные пункты в контекстном меню контакта для запроса и выдачи авторизации и статуса
  присутствия
- Дополнительные настройки автоматического принятия запросов авторизации и статуса присутствия
- Названия аккаунтов: аккаунту можно дать своё название, которое видно на главном экране
- Пароль может быть длиной до 16 символов
- Резервное копирование и восстановление аккаунтов и настроек

## Интеграция с Jimm.Online

- Поддержка TURN-сервера Jimm.Online для голосовых звонков
- Передача изображений, видео и голосовых сообщений через HTTP Upload Jimm.Online
- Голосовые звонки работают между следующими клиентами OSCAR/ICQ: Jimm (от Jimm.Online, не все
  версии Jimm), JasmineNG и QipIM-Android

## Голосовые звонки для аккаунтов OSCAR/ICQ

Приложение поддерживает голосовые звонки через OSCAR. Для звонка можно использовать:

- TURN-сервер самого сервиса OSCAR (Jimm.Online)
- свой TURN-сервер
- STUN- и TURN-серверы аккаунта Jabber, выбранного в настройках приложения

См. раздел **Голосовые звонки OSCAR/ICQ** в настройках. У аккаунта OSCAR/ICQ может быть и своя
настройка: см. **Ретранслятор для звонков** в профиле аккаунта.

## Передача файлов для аккаунтов OSCAR/ICQ

При отправке файла приложение использует:

1. сервер HTTP Upload, если он включён для аккаунта
2. иначе ARS Proxy, если он задан

Если нет ни того, ни другого, отправить файл нельзя. Принимать файлы всё равно можно; если
отправитель предлагает прямую передачу, приложение попробует её, но, скорее всего, безуспешно.

## Сборка

Нужны JDK 21 и Android SDK.

```
gradlew assembleDebug
```

`gradlew assembleRelease` собирает установочный файл и увеличивает номер версии в `version.txt`.
Файлы APK копируются в `builds/`.

## Авторы

- **Иван Кудряков (Telegram: @ivansuper)**: автор оригинальной Jasmine IM
- **Александр Мельников ([@ALEXGREENCH](https://github.com/ALEXGREENCH))**: возродил и обновил
  Jasmine IM, [ALEXGREENCH/JasmineIM](https://github.com/ALEXGREENCH/JasmineIM)

## Эта версия

- **Symnok ([@Symnok](https://github.com/Symnok))**: JasmineNG и версия Jasmine IM, на которой она
  основана, [Symnok/JasmineIM](https://github.com/Symnok/JasmineIM) и версия QipIM, на которой она
  основана, [Symnok/QipIM-Android](https://github.com/Symnok/QipIM-Android)

## Отказ от ответственности

JasmineNG не связан с Mail.Ru Group, QIP и AOL, не одобрен и не спонсируется ими.

ICQ, AOL, QIP, Mail.Ru и все остальные названия продуктов, логотипы и бренды являются товарными
знаками или зарегистрированными товарными знаками соответствующих владельцев. Они используются
только для идентификации.

## Лицензия

JasmineNG — свободная программа, распространяемая по лицензии
[GNU General Public License v3](LICENSE).
