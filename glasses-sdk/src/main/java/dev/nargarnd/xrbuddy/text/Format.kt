package dev.nargarnd.xrbuddy.text

import java.util.Locale

/**
 * This format with [args], with a decimal point and plain digits in every language: for the log, the
 * device report, files and the glasses. A number that the user reads follows the user's language: it
 * is an argument of a string resource (docs/TRANSLATING.md).
 */
fun String.us(vararg args: Any?): String = String.format(Locale.US, this, *args)
