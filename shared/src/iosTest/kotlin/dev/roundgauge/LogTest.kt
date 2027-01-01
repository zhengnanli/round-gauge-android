package dev.roundgauge

import kotlin.test.Test

class LogTest {
    /** NSLog takes a String of Kotlin for C characters: this ended the app at its start */
    @Test fun log() = log("50 % ± 3 m, %@")
}
