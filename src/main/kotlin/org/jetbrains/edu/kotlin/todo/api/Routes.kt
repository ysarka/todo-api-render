package org.jetbrains.edu.kotlin.todo.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.jetbrains.edu.kotlin.todo.auth.TokenAuthService
import org.jetbrains.edu.kotlin.todo.domain.AuthResponse
import org.jetbrains.edu.kotlin.todo.domain.CreateTodoRequest
import org.jetbrains.edu.kotlin.todo.domain.ErrorResponse
import org.jetbrains.edu.kotlin.todo.domain.LoginRequest
import org.jetbrains.edu.kotlin.todo.domain.MeResponse
import org.jetbrains.edu.kotlin.todo.domain.RegisterRequest
import org.jetbrains.edu.kotlin.todo.domain.Todo
import org.jetbrains.edu.kotlin.todo.domain.TodoResponse
import org.jetbrains.edu.kotlin.todo.domain.UpdateTodoRequest
import org.jetbrains.edu.kotlin.todo.domain.User
import org.jetbrains.edu.kotlin.todo.storage.InMemoryStore
import org.jetbrains.edu.kotlin.todo.storage.UsernameTakenException
import java.time.Instant
import io.ktor.server.response.respond

private const val MAX_BODY_BYTES = 64 * 1024
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val usernameRegex = Regex("^[A-Za-z0-9_]{3,32}$")
private val tagRegex = Regex("^[a-z0-9-]{1,32}$")

/** Wire up the HTTP routes defined in `docs/API.md`. */
fun Route.registerRoutes(store: InMemoryStore, auth: TokenAuthService) {
    get("/health") {
        call.respond(mapOf("status" to "ok"))
    }

    post("/auth/register") {
        val req = call.readJsonOrError<RegisterRequest>() ?: return@post
        val username = req.username ?: return@post call.error(HttpStatusCode.BadRequest, "bad_request", "missing username")
        val password = req.password ?: return@post call.error(HttpStatusCode.BadRequest, "bad_request", "missing password")
        if (!validUsername(username) || !validPassword(password)) {
            return@post call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid username or password")
        }
        try {
            val (user, token) = auth.register(username, password)
            call.respond(HttpStatusCode.Created, AuthResponse(user.id, user.username, token))
        } catch (_: UsernameTakenException) {
            call.error(HttpStatusCode.Conflict, "conflict", "username already exists")
        }
    }

    post("/auth/login") {
        val req = call.readJsonOrError<LoginRequest>() ?: return@post
        val username = req.username ?: return@post call.error(HttpStatusCode.BadRequest, "bad_request", "missing username")
        val password = req.password ?: return@post call.error(HttpStatusCode.BadRequest, "bad_request", "missing password")
        val result = auth.login(username, password)
            ?: return@post call.error(HttpStatusCode.Unauthorized, "unauthorized", "unknown username or wrong password")
        val (user, token) = result
        call.respond(AuthResponse(user.id, user.username, token))
    }

    get("/auth/me") {
        val user = call.requireUser(auth) ?: return@get
        call.respond(MeResponse(user.id, user.username))
    }

    post("/todos") {
        val user = call.requireUser(auth) ?: return@post
        val req = call.readJsonOrError<CreateTodoRequest>() ?: return@post
        val rawTitle = req.title ?: return@post call.error(HttpStatusCode.BadRequest, "bad_request", "missing title")
        val title = rawTitle.trim()
        val description = req.description ?: ""
        val tags = req.tags ?: emptyList()
        if (!validTitle(title) || !validDescription(description) || !validTags(tags)) {
            return@post call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid todo")
        }
        val todo = store.createTodo(user.id, title, description, tags)
        call.respond(HttpStatusCode.Created, todo.toResponse())
    }

    get("/todos") {
        val user = call.requireUser(auth) ?: return@get

        val completed = call.request.queryParameters["completed"]?.let {
            when (it) {
                "true" -> true
                "false" -> false
                else -> return@get call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid completed")
            }
        }

        val tag = call.request.queryParameters["tag"]
        val q = call.request.queryParameters["q"]

        val sort = call.request.queryParameters["sort"] ?: "-created"
        if (sort !in setOf("created", "-created", "title", "-title")) {
            return@get call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid sort")
        }

        val limitParam = call.request.queryParameters["limit"]
        val offsetParam = call.request.queryParameters["offset"]

        val limit = if (limitParam == null) 20 else limitParam.toIntOrNull()
            ?: return@get call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid limit")

        val offset = if (offsetParam == null) 0 else offsetParam.toIntOrNull()
            ?: return@get call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid offset")

        if (limit !in 1..100 || offset < 0) {
            return@get call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid pagination")
        }

        var todos = store.listTodosForUser(user.id).asSequence()

        if (completed != null) todos = todos.filter { it.completed == completed }
        if (tag != null) todos = todos.filter { it.tags.contains(tag) }
        if (q != null) todos = todos.filter { it.title.contains(q, ignoreCase = true) }

        val sorted = when (sort) {
            "created" -> todos.sortedBy { it.createdAt }.toList()
            "-created" -> todos.sortedByDescending { it.createdAt }.toList()
            "title" -> todos.sortedBy { it.title }.toList()
            else -> todos.sortedByDescending { it.title }.toList()
        }

        call.respond(sorted.drop(offset).take(limit).map { it.toResponse() })
    }

    get("/todos/{id}") {
        val user = call.requireUser(auth) ?: return@get
        val todo = call.todoByPathId(store) ?: return@get
        if (todo.ownerId != user.id) return@get call.error(HttpStatusCode.Forbidden, "forbidden", "todo belongs to another user")
        call.respond(todo.toResponse())
    }

    patch("/todos/{id}") {
        val user = call.requireUser(auth) ?: return@patch
        val todo = call.todoByPathId(store) ?: return@patch
        if (todo.ownerId != user.id) return@patch call.error(HttpStatusCode.Forbidden, "forbidden", "todo belongs to another user")
        val req = call.readJsonOrError<UpdateTodoRequest>() ?: return@patch
        val title = req.title?.trim()
        if (title != null && !validTitle(title)) return@patch call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid title")
        if (req.description != null && !validDescription(req.description)) return@patch call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid description")
        if (req.tags != null && !validTags(req.tags)) return@patch call.error(HttpStatusCode.UnprocessableEntity, "unprocessable", "invalid tags")
        val updated = store.updateTodo(todo.id, title, req.description, req.tags, req.completed)!!
        call.respond(updated.toResponse())
    }

    delete("/todos/{id}") {
        val user = call.requireUser(auth) ?: return@delete
        val todo = call.todoByPathId(store) ?: return@delete
        if (todo.ownerId != user.id) return@delete call.error(HttpStatusCode.Forbidden, "forbidden", "todo belongs to another user")
        store.deleteTodo(todo.id)
        call.response.status(HttpStatusCode.NoContent)
    }
}

private suspend inline fun <reified T> ApplicationCall.readJsonOrError(): T? {
    val ct = request.header(HttpHeaders.ContentType)
    if (ct == null || !ct.lowercase().contains("application/json")) {
        error(HttpStatusCode.BadRequest, "bad_request", "expected application/json")
        return null
    }
    val body = try {
        receiveText()
    } catch (_: Exception) {
        error(HttpStatusCode.BadRequest, "bad_request", "malformed JSON")
        return null
    }
    if (body.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) {
        error(HttpStatusCode.PayloadTooLarge, "payload_too_large", "request body too large")
        return null
    }
    if (body.isBlank()) {
        error(HttpStatusCode.BadRequest, "bad_request", "missing request body")
        return null
    }
    return try {
        json.decodeFromString<T>(body)
    } catch (_: SerializationException) {
        error(HttpStatusCode.BadRequest, "bad_request", "malformed JSON")
        null
    } catch (_: IllegalArgumentException) {
        error(HttpStatusCode.BadRequest, "bad_request", "malformed JSON")
        null
    }
}

private suspend fun ApplicationCall.requireUser(auth: TokenAuthService): User? {
    val header = request.header(HttpHeaders.Authorization) ?: return unauthorized()
    if (!header.startsWith("Bearer ")) return unauthorized()
    val token = header.removePrefix("Bearer ").trim()
    if (token.isEmpty()) return unauthorized()
    return auth.validate(token) ?: unauthorized()
}

private suspend fun ApplicationCall.unauthorized(): User? {
    error(HttpStatusCode.Unauthorized, "unauthorized", "missing or invalid token")
    return null
}

private suspend fun ApplicationCall.todoByPathId(store: InMemoryStore): Todo? {
    val id = parameters["id"] ?: ""
    val todo = store.findTodoById(id)
    if (todo == null) error(HttpStatusCode.NotFound, "not_found", "todo not found")
    return todo
}

private suspend fun ApplicationCall.error(status: HttpStatusCode, code: String, message: String) {
    respond(status, ErrorResponse(code, message))
}

private fun Todo.toResponse(): TodoResponse = TodoResponse(
    id = id,
    title = title,
    description = description,
    tags = tags,
    completed = completed,
    createdAt = formatTime(createdAt),
    updatedAt = formatTime(updatedAt),
)

private fun validUsername(username: String) = usernameRegex.matches(username)

private fun validPassword(password: String) =
    password.length in 6..128 && password.all { it.code in 32..126 }

private fun formatTime(epochMillis: Long): String {
    return Instant.ofEpochMilli(epochMillis)
        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        .toString()
}

private fun validTitle(title: String) = title.length in 1..200

private fun validDescription(description: String) = description.length <= 2000

private fun validTags(tags: List<String>) = tags.size <= 16 && tags.all { tagRegex.matches(it) }
