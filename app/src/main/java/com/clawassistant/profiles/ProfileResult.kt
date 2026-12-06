package com.clawassistant.profiles

/** Result of a profile action: it worked (Ok) or here is a message for the user (Error). */
sealed class ProfileResult<out T> {
    data class Ok<out T>(val value: T) : ProfileResult<T>()
    data class Error(val message: String) : ProfileResult<Nothing>()
}
