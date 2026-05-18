package org.jetbrains.edu.kotlin.todo.auth

import org.jetbrains.edu.kotlin.todo.domain.User
import org.jetbrains.edu.kotlin.todo.storage.InMemoryStore
import org.jetbrains.edu.kotlin.todo.util.PasswordHasher
import java.util.UUID

class TokenAuthService(private val store: InMemoryStore) {
    private val tokenToUserId = LinkedHashMap<String, String>()

    @Synchronized
    fun register(username: String, password: String): Pair<User, String> {
        val user = store.createUser(username, PasswordHasher.hash(password))
        val token = issueToken(user)
        return user to token
    }

    @Synchronized
    fun login(username: String, password: String): Pair<User, String>? {
        val user = store.findUserByUsername(username) ?: return null
        if (!PasswordHasher.verify(password, user.passwordHash)) return null
        val token = issueToken(user)
        return user to token
    }

    @Synchronized
    fun validate(token: String): User? {
        val userId = tokenToUserId[token] ?: return null
        return store.findUserById(userId)
    }

    private fun issueToken(user: User): String {
        val token = "tok_${UUID.randomUUID()}"
        tokenToUserId[token] = user.id
        return token
    }
}
