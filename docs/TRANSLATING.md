# Texts and languages

XR Buddy's base language is English. Every text that the user reads is a string resource, so that it can
be translated. The app follows the phone's language, or the language that the user gives XR Buddy in
Android's per-app language setting (Settings › Language opens it). It has no language picker of its own.

The work to make the whole app translatable, and Spanish as the first other language, is
[#220](https://github.com/Nargarnd/XR-Buddy/issues/220).

## Add a text

1. Put it into the file of its area in `app/src/main/res/values/`: `strings_<area>.xml`
   (`strings_settings.xml`, `strings_notification.xml`, `strings_session.xml`…). `strings.xml` holds only
   the app's name and what Android itself shows. A text of the `glasses-sdk` module goes into
   `glasses-sdk/src/main/res/values/strings_glasses.xml`.
2. Name it by area and place, in lower case: `settings_session_autostart`, and `…_caption`,
   `…_unavailable` (why it is greyed out) for what belongs to it.
3. Use it: `stringResource(R.string.…)` in Compose, `getString(R.string.…)` where there is a `Context`,
   [`UiText`](#a-message-from-code-with-no-context) where there is none. This includes what TalkBack
   reads (`contentDescription`), notifications, toasts and the tours.
4. Write a comment above it when a translator can't know what it is: a short label, a word with two
   meanings, a place with little room, a name of a control of the phone's system.

Rules for the text itself:

- **One sentence, one resource.** Do not build a sentence from parts (`"Lock " + what`, `"… to the $where"`):
  the order of the words changes between languages. Write each full sentence, as
  `notification_input_on_phone` and `notification_input_on_glasses` do.
- **A value is a format argument with its position:** `%1$s`, `%2$d`. A percent sign beside an argument
  is `%%`.
- **A count is a plural resource** (`<plurals>`), also when English has one form for the numbers used.
- **A number that the user reads** follows the user's language: give it as a format argument, or format it
  with the default locale. A number for the log, the device report, a file or the glasses has a point in
  every language: `"%.1f Hz".us(rate)` (`dev.nargarnd.xrbuddy.text.us`).
- **A name that is not translated** has `translatable="false"`.

## A message from code with no Context

Reasons and errors are made in classes that know nothing of Android's resources, and the same message is
often shown and logged. They use `UiText` (`glasses-sdk`, package `dev.nargarnd.xrbuddy.text`), which holds
the resource and its arguments:

```kotlin
val why = UiText(R.string.loop_reason, 5, 60, Cause.Replugged.label, TRY_AGAIN)  // an argument can be a UiText
Text(why.text())          // Compose: the user's language
why.text(context)         // elsewhere: the language of this context
log("stopped: $why")      // toString() is always English
```

- **Never show `"$why"` or `why.toString()` to the user:** it is the English text.
- `UiText.plural(R.plurals.…, count, …)` is a text with a count.
- `UiText.plain("…")` is for words that are not ours, such as an exception's message or a device's name.
- `UiText.language("ja")` is the name of a language, in the user's language.
- Two messages are equal when their resource and arguments are. A unit test compares them so, or by their
  English text after `EnglishTexts.install()` (`RestartGuardTest`).

## When the language changes while the app runs

A screen follows by itself. What lives outside an activity does not: XR Space's own controls, the names of
its windows, the list of the apps, the notification. `XrBuddyApp.followLanguage` tells them, when the app's
configuration changes and when a screen opens, and they read their texts again from the app's resources.
An overlay reads its texts each time it shows, from the app's context and not from its
window's, which stays in the language it was made in. In a view's `apply` block, `context` is the view's: the window's.

Android can give the process the phone's language only, without the one chosen for the app (seen at Stop).
The application and the services that show a text therefore override `getResources` with
`AppLanguage.OwnResources`; a new service with a text must do the same. The diag check `language` shows both.

## What stays in English

- The log, the device report, the crash record and the output of the diag checks: a bug report must be
  readable, and `tools/regression/smoke.sh` matches lines of the log.
- "Last result" of Check head tracking: it is the copy that the device report has. The error in brackets at the
  end of a message ("The glasses did not take a command (…)"), for a bug report.
- The names XR Buddy, XR Space, Glasses Home, HUD, Shizuku and Moonlight.
- The names of the display modes: Standard, Wide, 3D, 3D Game, HUD.
- The docs, issues, commits and PRs.

The stream's own screens come from the Artemis module, which has translations of its own.

## Spanish

One translation in Spain's Spanish serves all Spanish-speaking regions. The app says **tú**: "Conecta las gafas",
"Toca para reintentar". Short and plain; on a button or in a tight row the shorter word wins. Only the first word
of a title or a button has a capital ("Reproducir un vídeo"). A name of the phone's system is the one that Android
or the maker shows in Spanish ("Depuración inalámbrica"); where the makers differ, each has its own text
(`setup_about_phone`, `…_xiaomi`, `…_samsung`). The names in "What stays in English" have no article where the
sentence reads well without one ("Abriendo Glasses Home…").

| English | Spanish | Note |
| --- | --- | --- |
| glasses | gafas | |
| phone | teléfono | not "móvil" |
| app | app | plural "apps" |
| session | sesión | Start: Empezar sesión. Stop: Terminar sesión. Not "iniciar" or "cerrar sesión": those are log in and log out |
| trackpad | trackpad | |
| pointer, cursor | puntero | |
| tap / hold / drag | toca / mantén pulsado / arrastra | |
| display (of the glasses) | pantalla | |
| screen (a page of the app) | pantalla | |
| work display | pantalla de trabajo | |
| display mode | modo de pantalla | its names stay in English |
| glasses picture | imagen de las gafas | |
| head tracking | seguimiento de la cabeza | |
| Anchor / Follow / Off | Fijo / Seguir / No | the glasses' head tracking modes |
| Recenter | Recentrar | |
| motion sensor | sensor de movimiento | |
| calibrate | calibrar | |
| depth | profundidad | |
| Weak / Medium / Strong | Suave / Media / Fuerte | of the depth |
| lens tint | tinte de las lentes | |
| screen protection | protección de pantalla | |
| dim / dark | atenuar / oscurecer | |
| window | ventana | |
| layout | distribución | |
| running apps | apps abiertas | |
| favourites | favoritos | |
| folder | carpeta | |
| preset | preajuste | |
| settings | ajustes | |
| setup | configuración | |
| permission | permiso | |
| key service | servicio de teclas | |
| film remote | control remoto | also for the other remotes: el control remoto |
| film / video | película / vídeo | |
| stream | streaming | |
| camera peek | vistazo con la cámara | |
| tour | tour | |
| device report | informe del dispositivo | |
| log | registro | |
| plug in / unplug | conectar / desconectar | |
| greyed out | desactivado | |

## The check

`UntranslatedTextsTest` (a unit test, so CI runs it) reads the Kotlin sources of `app` and `glasses-sdk` and
fails on a literal that reads like a text for the user and is not in
`app/src/test/resources/texts-in-english.txt`: strings that look like a text and stay in English on purpose.
Add a line for a new one; a reviewer sees it there.

When such a string goes from the code, take its line out of the list:

```powershell
$env:XRBUDDY_UPDATE_TEXTS=1; .\gradlew.bat :app:testDebugUnitTest --tests "*UntranslatedTextsTest"; $env:XRBUDDY_UPDATE_TEXTS=$null
```

The check misses a text in lower case that is made far from the control that shows it (a part
of a sentence), and an exception's message that a screen shows. The pseudo-locale shows both. A control of
your own that shows a text goes into `SHOWN` in `KotlinTexts.kt`.

## The check of the translations

`TranslationsTest` (a unit test) reads every `values-<language>` folder. It fails when a text is missing or is not
in English any more, and when its format arguments are not those of the English text. Android's lint checks the
same from its side (missing and left-over texts, wrong formats); CI runs both:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "*TranslationsTest" :app:lintDebug :glasses-sdk:lintDebug
```

So a new or changed English text needs its translation in the same PR.

## See what is missing: the pseudo-locale

Debug builds have the language `en-XA`, made from the English texts at build time: each one gets accents and
is longer. A text in plain English on such a screen is not a resource yet, and a text that is cut shows where
a longer language will not fit.

```powershell
adb shell cmd locale set-app-locales dev.nargarnd.xrbuddy.debug --locales en-XA   # the debug build only
adb shell cmd locale set-app-locales dev.nargarnd.xrbuddy.debug --locales ""      # back to the phone's language
```

## Add a language

Set `texts_language` (`glasses-sdk/src/main/res/values/strings_language.xml`) to the language's tag in its folder:
names that Java gives, such as those of a film's audio tracks, follow it.

1. While it is in the works, its texts are in `app/src/debug/res/values-<language>/` and
   `glasses-sdk/src/debug/res/values-<language>/`, in files with the same names as the English ones, and its line is
   in `app/src/debug/res/xml/locales_config.xml`: debug builds have it, release builds do not.
2. The last step before the release is a review of every screen in that language: the phone's screens (Settings
   and its pages, the guided setup, the video page, the glasses panel), the three remotes, upright and sideways, the
   tours, Glasses Home, the HUD, XR Space, the call card and the notification, with the font size at its default
   and at its largest, and a sample with TalkBack. A text that is cut gets a shorter translation first; only when
   there is none, a layout that lets it grow and that looks the same in English.
3. Then move the texts to
   `src/main/res/values-<language>/` of the two modules and add the language to `app/src/main/res/xml/locales_config.xml`.
   `key_service_label` stays in the debug folder too, with "debug" in it; `src/main` gets it without that word.
   Name the language in `README.md`.
   Settings › Language is there as soon as a build has more than one language.
