# Texts and languages

XR Buddy's base language is English. Every text that the user reads is a string resource, so that it can
be translated. The app follows the phone's language, or the language that the user gives XR Buddy in
Android's per-app language setting (Settings › Language opens it). It has no language picker of its own.

The work to make the whole app translatable, and Spanish as the first other language, is
[#220](https://github.com/Nargarnd/XR-Buddy/issues/220). Until it is done, some texts are still literals
in the code: `app/src/test/resources/texts-to-move.txt` lists them.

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
its windows, the list of the apps. `XrBuddyApp.onConfigurationChanged` tells them, and they read their texts
again from the app's resources. An overlay reads its texts each time it shows, from the app's context and not from its
window's, which stays in the language it was made in. In a view's `apply` block, `context` is the view's: the window's.

## What stays in English

- The log, the device report, the crash record and the output of the diag checks: a bug report must be
  readable, and `tools/regression/smoke.sh` matches lines of the log.
- The names XR Buddy, XR Space, Glasses Home, HUD, Shizuku and Moonlight.
- The names of the display modes: Standard, Wide, 3D, 3D Game, HUD.
- The docs, issues, commits and PRs.

The stream's own screens come from the Artemis module, which has translations of its own.

## The check

`UntranslatedTextsTest` (a unit test, so CI runs it) reads the Kotlin sources of `app` and `glasses-sdk` and
fails on a literal that reads like a text for the user and is in neither of its lists:

- `app/src/test/resources/texts-to-move.txt`: the texts that were in the code when the check came. It only
  gets shorter.
- `app/src/test/resources/texts-in-english.txt`: strings that look like a text and stay in English on
  purpose. Add a line for a new one; a reviewer sees it there.

After moving texts, take their lines out of the list:

```powershell
$env:XRBUDDY_UPDATE_TEXTS=1; .\gradlew.bat :app:testDebugUnitTest --tests "*UntranslatedTextsTest"; $env:XRBUDDY_UPDATE_TEXTS=$null
```

The number of texts left in each area is in `app/build/reports/texts/texts-to-move.txt`, and in the summary
of each CI run. The check misses a text in lower case that is made far from the control that shows it (a part
of a sentence), and an exception's message that a screen shows. The pseudo-locale shows both. A control of
your own that shows a text goes into `SHOWN` in `KotlinTexts.kt`.

## See what is left: the pseudo-locale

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

1. While it is in the works, its texts are in `app/src/debug/res/values-<language>/` and its line is in
   `app/src/debug/res/xml/locales_config.xml`: debug builds have it, release builds do not.
2. When every text is translated and every screen has been checked in that language, move the texts to
   `app/src/main/res/values-<language>/` and add the language to `app/src/main/res/xml/locales_config.xml`.
   Settings › Language is there as soon as a build has more than one language.
