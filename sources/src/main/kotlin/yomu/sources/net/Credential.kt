package yomu.sources.net

import java.util.Base64

/** The user's sign-in for one server. Never printed. */
sealed interface Credential {
    data object None : Credential

    class Password(val user: String, val password: String) : Credential {
        override fun toString(): String = "Password(hidden)"
    }

    class ApiKey(val key: String) : Credential {
        override fun toString(): String = "ApiKey(hidden)"
    }
}

/** A key copied from a web page can bring line breaks and invisible characters. In a header they would crash the request. */
internal fun Credential.ApiKey.clean(): String = key.filter { it in '!'..'~' }

/** Komga and Kavita take a key in the same header. */
internal fun Credential.headers(): Map<String, String> = when (this) {
    Credential.None -> emptyMap()
    is Credential.Password -> {
        val pair = Base64.getEncoder().encodeToString("$user:$password".encodeToByteArray())
        mapOf("Authorization" to "Basic $pair")
    }
    is Credential.ApiKey -> mapOf("X-API-Key" to clean())
}
