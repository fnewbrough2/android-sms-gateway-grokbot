package me.capcom.smsgateway.modules.localserver.auth

import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext

/** Null for the user name and password, which allow everything. */
private fun RoutingContext.tokenScopes(): Set<String>? {
    if (call.principal<UserIdPrincipal>() != null) return null

    return try {
        call.principal<JWTPrincipal>()?.getListClaim("scopes", String::class).orEmpty()
            .map { it.trim() }
            .filterTo(mutableSetOf()) { it.isNotEmpty() }
    } catch (e: Exception) {
        android.util.Log.d("ScopeAuthorization", "Failed to parse scopes claim", e)
        emptySet()
    }
}

/** A token can only pass on what it may do itself. */
suspend fun RoutingContext.requireCanGrant(scopes: List<String>): Boolean {
    val own = tokenScopes() ?: return true
    if (AuthScopes.AllAny.value in own || scopes.all { it.trim() in own }) return true

    call.respond(
        HttpStatusCode.Forbidden,
        mapOf("message" to "A token can't create one with more scopes than its own")
    )
    return false
}

suspend fun RoutingContext.requireScope(
    scope: AuthScopes,
    exact: Boolean = false
): Boolean {
    if (call.principal<UserIdPrincipal>() != null && !exact) {
        return true
    }

    val jwtPrincipal = call.principal<JWTPrincipal>()
    if (jwtPrincipal == null) {
        call.respond(HttpStatusCode.Unauthorized, mapOf("message" to "Unauthorized"))
        return false
    }

    val scopes = tokenScopes().orEmpty()

    if (exact && scopes.singleOrNull() != scope.value) {
        call.respond(HttpStatusCode.Forbidden, mapOf("message" to "Insufficient permissions"))
        return false
    }

    if (AuthScopes.AllAny.value in scopes || scope.value in scopes) {
        return true
    }

    call.respond(HttpStatusCode.Forbidden, mapOf("message" to "Insufficient permissions"))
    return false
}
