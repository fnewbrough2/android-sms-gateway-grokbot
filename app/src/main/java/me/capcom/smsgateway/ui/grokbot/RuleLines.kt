package me.capcom.smsgateway.ui.grokbot

import android.widget.EditText

/** Rule lists are edited as text with one rule per line. */
fun EditText.showLines(rules: List<String>) = setText(rules.joinToString("\n"))

fun EditText.lines(): List<String> =
    text?.lines().orEmpty().map(String::trim).filter(String::isNotEmpty).distinct()
