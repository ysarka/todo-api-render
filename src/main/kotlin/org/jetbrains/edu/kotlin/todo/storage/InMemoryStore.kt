package org.jetbrains.edu.kotlin.todo.storage

import org.jetbrains.edu.kotlin.todo.domain.Todo
import org.jetbrains.edu.kotlin.todo.domain.User
import java.util.UUID

class InMemoryStore {
    private val usersById = LinkedHashMap<String, User>()
    private val usersByUsername = LinkedHashMap<String, User>()
    private val todosById = LinkedHashMap<String, Todo>()

    @Synchronized
    fun createUser(username: String, passwordHash: String): User {
        if (usersByUsername.containsKey(username)) throw UsernameTakenException(username)
        val user = User(id = "u_${UUID.randomUUID()}", username = username, passwordHash = passwordHash)
        usersById[user.id] = user
        usersByUsername[user.username] = user
        return user
    }

    @Synchronized
    fun findUserByUsername(username: String): User? = usersByUsername[username]

    @Synchronized
    fun findUserById(id: String): User? = usersById[id]

    @Synchronized
    fun createTodo(ownerId: String, title: String, description: String, tags: List<String>): Todo {
        val now = System.currentTimeMillis()
        val todo = Todo(
            id = "t_${UUID.randomUUID()}",
            ownerId = ownerId,
            title = title,
            description = description,
            tags = tags,
            completed = false,
            createdAt = now,
            updatedAt = now,
        )
        todosById[todo.id] = todo
        return todo
    }

    @Synchronized
    fun findTodoById(id: String): Todo? = todosById[id]

    @Synchronized
    fun listTodosForUser(ownerId: String): List<Todo> =
        todosById.values.filter { it.ownerId == ownerId }

    @Synchronized
    fun updateTodo(
        id: String,
        title: String?,
        description: String?,
        tags: List<String>?,
        completed: Boolean?,
    ): Todo? {
        val current = todosById[id] ?: return null
        val updated = current.copy(
            title = title ?: current.title,
            description = description ?: current.description,
            tags = tags ?: current.tags,
            completed = completed ?: current.completed,
            updatedAt = System.currentTimeMillis(),
        )
        todosById[id] = updated
        return updated
    }

    @Synchronized
    fun deleteTodo(id: String): Boolean = todosById.remove(id) != null
}

class UsernameTakenException(username: String) : RuntimeException("username '$username' already taken")
