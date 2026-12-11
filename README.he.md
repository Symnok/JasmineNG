# JasmineNG

[English](README.md) | [Русский](README.ru.md) | [Українська](README.uk.md) | [עברית](README.he.md)

<div dir="rtl">

תוכנת JasmineNG היא לקוח לאנדרואיד התואם ל-Jabber/XMPP ול-OSCAR/ICQ, המבוסס על
[JasmineIM](https://github.com/Symnok/JasmineIM).

הגדרות מוכנות לשרתי ICQ: ‏KICQ, ‏Mandarin, ‏Jimm.Online, ‏logon.chat ו-NINA. אפשר גם להזין שרת משלכם.

אפשר להצפין הודעות ICQ מקצה לקצה: ראו [ENCRYPTION.md](ENCRYPTION.md) (באנגלית).

## השינויים לעומת JasmineIM

- תיקוני באגים
- תמיכה ב-OMEMO ב-Jabber
- שיחות קוליות ב-Jabber
- שיחות קוליות ב-OSCAR/ICQ (עם JasmineNG, ‏QipIM ו-Jimm)
- העברת קבצים ב-Jabber
- העברת קבצים ב-OSCAR/ICQ באמצעות ARS Proxy
- העברת קבצים ב-OSCAR באמצעות Open OSCAR File Upload API (נתמך ב-Jimm.Online)
- אפשרויות נוספות בתפריט איש הקשר לבקשה ולמתן של הרשאה וסטטוס נוכחות
- הגדרות נוספות לאישור אוטומטי של בקשות הרשאה ונוכחות
- שמות חשבונות: אפשר לתת לחשבון שם משלכם, והוא יוצג במסך הראשי
- הסיסמה יכולה להכיל עד 16 תווים
- גיבוי ושחזור של חשבונות והגדרות

## בנייה

נדרשים JDK 21 ו-Android SDK.

<div dir="ltr">

```
gradlew assembleDebug
```

</div>

הפקודה `gradlew assembleRelease` בונה את קובץ ההתקנה ומעלה את מספר הגרסה בקובץ `version.txt`.
קובצי ה-APK מועתקים לתיקייה `builds/`.

## קרדיטים

- **איוואן קודריאקוב (Telegram: @ivansuper)**: יוצר Jasmine IM המקורית
- **אלכסנדר מלניקוב ([@ALEXGREENCH](https://github.com/ALEXGREENCH))**: הגרסה המחודשת והמעודכנת של
  Jasmine IM, [ALEXGREENCH/JasmineIM](https://github.com/ALEXGREENCH/JasmineIM)

## הגרסה הזו

- **Symnok ([@Symnok](https://github.com/Symnok))**: ‏JasmineNG, וגם גרסת Jasmine IM שעליה היא
  מבוססת, [Symnok/JasmineIM](https://github.com/Symnok/JasmineIM)

## רישיון

JasmineNG היא תוכנה חופשית, המופצת תחת [GNU General Public License v3](LICENSE).

</div>
