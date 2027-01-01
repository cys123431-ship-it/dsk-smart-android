package com.dskapp.data.github

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Base64

class GitHubError(val status: Int, message: String) : IOException(message)

/** Someone changed the same files since they were read. */
class GitHubConflict(val paths: List<String>) :
    IOException("읽은 뒤에 다른 사람이 바꾼 파일이 있어 덮어쓰지 않았습니다: ${paths.take(5).joinToString(", ")}")

data class Repo(val fullName: String, val isPrivate: Boolean, val defaultBranch: String, val description: String, val canPush: Boolean, val updatedAt: String)
data class Branch(val name: String, val sha: String, val isProtected: Boolean)
data class TreeFile(val path: String, val sha: String, val size: Long)
data class RepoTree(val commit: String, val files: List<TreeFile>, val truncated: Boolean)
data class FileContent(val path: String, val sha: String, val text: String?)
data class Commit(val sha: String, val message: String, val author: String, val date: String)
data class PullRequest(val number: Int, val title: String, val body: String, val state: String, val head: String, val headSha: String, val base: String, val merged: Boolean, val mergeable: Boolean?, val draft: Boolean, val url: String)
data class Issue(val number: Int, val title: String, val body: String, val state: String, val author: String, val comments: Int, val url: String)
data class Comment(val author: String, val body: String, val date: String)
data class WorkflowRun(val id: Long, val name: String, val title: String, val branch: String, val status: String, val conclusion: String?, val sha: String, val createdAt: String, val url: String)
data class RunJob(val id: Long, val name: String, val status: String, val conclusion: String?, val failedSteps: List<String>)
data class Artifact(val id: Long, val name: String, val size: Long, val expired: Boolean)
data class Release(val id: Long, val tag: String, val name: String, val body: String, val draft: Boolean, val prerelease: Boolean, val url: String, val assets: List<ReleaseAsset>)
data class ReleaseAsset(val id: Long, val name: String, val size: Long)

/** One file in a commit; null [text] deletes it. [baseSha] is the blob that was read, null for a new file. */
data class FileChange(val path: String, val baseSha: String?, val text: String?)

/**
 * The parts of GitHub's REST API the app uses. Nothing here retries a write: a commit, merge
 * or release must happen once or fail visibly.
 */
class GitHubApi(
    private val client: OkHttpClient,
    private val api: String,
    private val token: String
) {
    private val json = Json { ignoreUnknownKeys = true }

    // ---------------------------------------------------------------- account and repositories

    suspend fun login(): String = get("user").obj().str("login")

    suspend fun repos(page: Int = 1): List<Repo> =
        get("user/repos", "per_page" to "100", "sort" to "updated", "page" to "$page").arr().map(::repo)

    suspend fun repo(fullName: String): Repo = repo(get("repos/$fullName"))

    suspend fun branches(repo: String): List<Branch> = pages("repos/$repo/branches").map {
        val branch = it.obj()
        Branch(branch.str("name"), branch["commit"].obj().str("sha"), branch.bool("protected"))
    }

    suspend fun head(repo: String, branch: String): String =
        get("repos/$repo/git/ref/heads/$branch").obj()["object"].obj().str("sha")

    /** Every file of a commit. GitHub cuts very large repositories off; [RepoTree.truncated] says so. */
    suspend fun tree(repo: String, branch: String): RepoTree {
        val commit = head(repo, branch)
        val tree = get("repos/$repo/git/trees/$commit", "recursive" to "1").obj()
        return RepoTree(
            commit = commit,
            files = tree["tree"].arr().map { it.obj() }.filter { it.str("type") == "blob" }
                .map { TreeFile(it.str("path"), it.str("sha"), it.long("size")) },
            truncated = tree.bool("truncated")
        )
    }

    /** Text is null for binary files and files over [MAX_TEXT_BYTES]. */
    suspend fun file(repo: String, file: TreeFile): FileContent {
        if (file.size > MAX_TEXT_BYTES) return FileContent(file.path, file.sha, null)
        val bytes = blob(repo, file.sha)
        return FileContent(file.path, file.sha, decodeText(bytes))
    }

    suspend fun blob(repo: String, sha: String): ByteArray {
        val content = get("repos/$repo/git/blobs/$sha").obj().str("content")
        return Base64.getMimeDecoder().decode(content)
    }

    suspend fun commits(repo: String, branch: String, path: String? = null): List<Commit> =
        get("repos/$repo/commits", "sha" to branch, "per_page" to "50", "path" to path).arr().map(::commit)

    /** What [branch] has on top of [tag], oldest first. */
    suspend fun commitsSince(repo: String, tag: String, branch: String): List<Commit> =
        get("repos/$repo/compare/$tag...$branch", "per_page" to "100").obj()["commits"].arr().map(::commit)

    // ---------------------------------------------------------------- writing

    suspend fun createBranch(repo: String, name: String, fromSha: String) {
        post("repos/$repo/git/refs", buildJsonObject { put("ref", "refs/heads/$name"); put("sha", fromSha) })
    }

    /**
     * Commits [changes] on top of [branch] as one commit and returns its sha.
     *
     * The branch may have moved since the files were read. Other files are fine; when one of
     * the changed files is different now, nothing is written and [GitHubConflict] names it.
     * The ref is moved without force, so a push in between makes GitHub refuse.
     */
    suspend fun commit(repo: String, branch: String, message: String, changes: List<FileChange>): String {
        require(changes.isNotEmpty()) { "커밋할 변경이 없습니다." }
        require(changes.map { it.path }.distinct().size == changes.size) { "같은 파일이 두 번 들어 있습니다." }
        changes.forEach { require(isSafePath(it.path)) { "쓸 수 없는 경로입니다: ${it.path}" } }
        val current = tree(repo, branch)
        val now = current.files.associate { it.path to it.sha }
        val moved = changes.filter { now[it.path] != it.baseSha }
        if (moved.isNotEmpty()) {
            if (current.truncated) throw GitHubError(0, "저장소가 너무 커서 파일이 바뀌었는지 확인할 수 없습니다.")
            throw GitHubConflict(moved.map { it.path })
        }
        val baseTree = get("repos/$repo/git/commits/${current.commit}").obj()["tree"].obj().str("sha")
        val entries = buildJsonArray {
            for (change in changes) {
                add(
                    buildJsonObject {
                        put("path", change.path)
                        put("mode", "100644")
                        put("type", "blob")
                        if (change.text == null) put("sha", JsonNull) else put("content", change.text)
                    }
                )
            }
        }
        val tree = post("repos/$repo/git/trees", buildJsonObject { put("base_tree", baseTree); put("tree", entries) })
        val commit = post(
            "repos/$repo/git/commits",
            buildJsonObject {
                put("message", message)
                put("tree", tree.obj().str("sha"))
                put("parents", JsonArray(listOf(JsonPrimitive(current.commit))))
            }
        ).obj().str("sha")
        send("PATCH", "repos/$repo/git/refs/heads/$branch", buildJsonObject { put("sha", commit); put("force", false) })
        return commit
    }

    // ---------------------------------------------------------------- pull requests and issues

    suspend fun pulls(repo: String, state: String = "open"): List<PullRequest> =
        get("repos/$repo/pulls", "state" to state, "per_page" to "50").arr().map(::pull)

    suspend fun pull(repo: String, number: Int): PullRequest = pull(get("repos/$repo/pulls/$number"))

    /** Unified diff of a pull request. */
    suspend fun pullDiff(repo: String, number: Int): String =
        text("repos/$repo/pulls/$number", accept = "application/vnd.github.diff")

    suspend fun createPull(repo: String, title: String, body: String, head: String, base: String): PullRequest = pull(
        post(
            "repos/$repo/pulls",
            buildJsonObject { put("title", title); put("body", body); put("head", head); put("base", base) }
        )
    )

    /** [headSha] is what the user looked at; GitHub refuses when something was pushed since. */
    suspend fun merge(repo: String, number: Int, headSha: String, method: String = "merge") {
        send("PUT", "repos/$repo/pulls/$number/merge", buildJsonObject { put("sha", headSha); put("merge_method", method) })
    }

    suspend fun closePull(repo: String, number: Int) {
        send("PATCH", "repos/$repo/pulls/$number", buildJsonObject { put("state", "closed") })
    }

    suspend fun issues(repo: String, state: String = "open"): List<Issue> =
        get("repos/$repo/issues", "state" to state, "per_page" to "50").arr()
            // GitHub lists pull requests as issues too.
            .filter { "pull_request" !in it.obj() }.map(::issue)

    suspend fun issue(repo: String, number: Int): Issue = issue(get("repos/$repo/issues/$number"))

    suspend fun createIssue(repo: String, title: String, body: String): Issue =
        issue(post("repos/$repo/issues", buildJsonObject { put("title", title); put("body", body) }))

    suspend fun setIssueOpen(repo: String, number: Int, open: Boolean) {
        send("PATCH", "repos/$repo/issues/$number", buildJsonObject { put("state", if (open) "open" else "closed") })
    }

    suspend fun comments(repo: String, number: Int): List<Comment> = pages("repos/$repo/issues/$number/comments").map {
        Comment(it.obj()["user"].obj().str("login"), it.obj().str("body"), it.obj().str("created_at"))
    }

    suspend fun comment(repo: String, number: Int, body: String) {
        post("repos/$repo/issues/$number/comments", buildJsonObject { put("body", body) })
    }

    // ---------------------------------------------------------------- builds

    suspend fun runs(repo: String, branch: String? = null): List<WorkflowRun> =
        get("repos/$repo/actions/runs", "per_page" to "30", "branch" to branch).obj()["workflow_runs"].arr().map {
            val run = it.obj()
            WorkflowRun(
                run.long("id"), run.str("name"), run.str("display_title"), run.str("head_branch"), run.str("status"),
                run.strOrNull("conclusion"), run.str("head_sha"), run.str("created_at"), run.str("html_url")
            )
        }

    suspend fun jobs(repo: String, runId: Long): List<RunJob> =
        get("repos/$repo/actions/runs/$runId/jobs", "per_page" to "100").obj()["jobs"].arr().map {
            val job = it.obj()
            RunJob(
                job.long("id"), job.str("name"), job.str("status"), job.strOrNull("conclusion"),
                job["steps"].arr().map { s -> s.obj() }.filter { s -> s.strOrNull("conclusion") == "failure" }.map { s -> s.str("name") }
            )
        }

    /** The end of a job's log, where the error is. */
    suspend fun jobLog(repo: String, jobId: Long, maxChars: Int = 60_000): String =
        text("repos/$repo/actions/jobs/$jobId/logs").let { if (it.length > maxChars) "…\n" + it.takeLast(maxChars) else it }

    suspend fun rerunFailed(repo: String, runId: Long) {
        post("repos/$repo/actions/runs/$runId/rerun-failed-jobs", JsonObject(emptyMap()))
    }

    suspend fun artifacts(repo: String, runId: Long): List<Artifact> =
        get("repos/$repo/actions/runs/$runId/artifacts", "per_page" to "100").obj()["artifacts"].arr().map {
            val artifact = it.obj()
            Artifact(artifact.long("id"), artifact.str("name"), artifact.long("size_in_bytes"), artifact.bool("expired"))
        }

    /** Artifacts always come as a zip file. */
    suspend fun downloadArtifact(repo: String, id: Long, target: File, onProgress: (Long) -> Unit = {}) =
        download("repos/$repo/actions/artifacts/$id/zip", null, target, onProgress)

    // ---------------------------------------------------------------- releases

    suspend fun releases(repo: String): List<Release> =
        get("repos/$repo/releases", "per_page" to "30").arr().map(::release)

    suspend fun createRelease(
        repo: String, tag: String, target: String, name: String, body: String, draft: Boolean, prerelease: Boolean
    ): Release = release(
        post(
            "repos/$repo/releases",
            buildJsonObject {
                put("tag_name", tag)
                put("target_commitish", target)
                put("name", name)
                put("body", body)
                put("draft", draft)
                put("prerelease", prerelease)
            }
        )
    )

    suspend fun publishRelease(repo: String, id: Long): Release =
        release(send("PATCH", "repos/$repo/releases/$id", buildJsonObject { put("draft", false) }))

    suspend fun downloadAsset(repo: String, id: Long, target: File, onProgress: (Long) -> Unit = {}) =
        download("repos/$repo/releases/assets/$id", "application/octet-stream", target, onProgress)

    suspend fun uploadAsset(repo: String, releaseId: Long, name: String, file: File, mime: String) {
        // Uploads have their own host; on a company server they share the API's host.
        val base = if (api == PUBLIC_API) "https://uploads.github.com" else api.replace("/api/v3", "/api/uploads")
        val url = "$base/repos/$repo/releases/$releaseId/assets".toHttpUrl().newBuilder().addQueryParameter("name", name).build()
        execute(request(url, null).post(file.asRequestBody(mime.toMediaType())).build()).close()
    }

    // ---------------------------------------------------------------- transport

    private suspend fun get(path: String, vararg query: Pair<String, String?>): JsonElement =
        parse(request(url(path, *query), null).build())

    private suspend fun post(path: String, body: JsonElement): JsonElement = send("POST", path, body)

    private suspend fun send(method: String, path: String, body: JsonElement): JsonElement =
        parse(request(url(path), null).method(method, jsonBody(body)).build())

    private suspend fun pages(path: String): List<JsonElement> = buildList {
        for (page in 1..MAX_PAGES) {
            val items = get(path, "per_page" to "100", "page" to "$page").arr()
            addAll(items)
            if (items.size < 100) break
        }
    }

    private suspend fun text(path: String, accept: String? = null): String = withContext(Dispatchers.IO) {
        execute(request(url(path), accept).build()).use { it.body?.string().orEmpty() }
    }

    private suspend fun download(path: String, accept: String?, target: File, onProgress: (Long) -> Unit): Unit =
        withContext(Dispatchers.IO) {
            execute(request(url(path), accept).build()).use { response ->
                val body = response.body ?: throw GitHubError(response.code, "빈 응답을 받았습니다.")
                val expected = body.contentLength()
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = body.byteStream().read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        total += read
                        onProgress(total)
                    }
                    if (expected >= 0 && total != expected) throw GitHubError(0, "파일을 끝까지 받지 못했습니다.")
                }
            }
        }

    private suspend fun parse(request: Request): JsonElement = withContext(Dispatchers.IO) {
        execute(request).use { response ->
            val text = response.body?.string().orEmpty()
            if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
        }
    }

    /** OkHttp drops the Authorization header when GitHub redirects a download to another host. */
    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw GitHubError(0, "GitHub에 연결할 수 없습니다. 네트워크를 확인해 주세요.")
        }
        if (response.isSuccessful) return@withContext response
        val text = response.use { it.body?.string().orEmpty().take(4_000) }
        throw GitHubError(response.code, explain(response, text))
    }

    private fun explain(response: Response, body: String): String {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val message = root?.strOrNull("message").orEmpty()
        val detail = (root?.get("errors") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.strOrNull("message") }.joinToString(" ")
        val hint = when {
            response.code == 401 -> "토큰이 만료됐거나 잘못됐습니다. 계정을 다시 연결해 주세요."
            response.code == 403 && response.header("X-RateLimit-Remaining") == "0" ->
                "GitHub 요청 한도를 다 썼습니다. 한 시간쯤 뒤에 다시 시도해 주세요."
            response.code == 403 -> "이 토큰에는 권한이 없습니다."
            response.code == 404 -> "찾을 수 없습니다. 이름이 틀렸거나 토큰에 이 저장소 권한이 없습니다."
            response.code == 409 -> "그 사이에 저장소가 바뀌었습니다. 새로 고친 뒤 다시 해 주세요."
            response.code == 422 -> "GitHub가 요청을 거절했습니다."
            else -> "GitHub 오류(${response.code})"
        }
        return listOf(hint, message, detail).filter { it.isNotBlank() }.distinct().joinToString(" ").take(400)
    }

    private fun request(url: HttpUrl, accept: String?): Request.Builder = Request.Builder().url(url)
        .header("Accept", accept ?: "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "dsk-smart-android")
        .header("Authorization", "Bearer $token")

    private fun url(path: String, vararg query: Pair<String, String?>): HttpUrl {
        val builder = api.trimEnd('/').toHttpUrl().newBuilder()
        // Segment by segment, so names with spaces or '#' are escaped and '..' cannot climb.
        path.split('/').forEach { builder.addPathSegment(it) }
        query.forEach { (name, value) -> if (value != null) builder.addQueryParameter(name, value) }
        return builder.build()
    }

    private fun jsonBody(body: JsonElement): RequestBody = body.toString().toRequestBody("application/json".toMediaType())

    // ---------------------------------------------------------------- reading answers

    private fun repo(element: JsonElement): Repo {
        val repo = element.obj()
        return Repo(
            repo.str("full_name"), repo.bool("private"), repo.str("default_branch"), repo.strOrNull("description").orEmpty(),
            (repo["permissions"] as? JsonObject)?.bool("push") ?: false, repo.str("updated_at")
        )
    }

    private fun pull(element: JsonElement): PullRequest {
        val pull = element.obj()
        return PullRequest(
            pull.long("number").toInt(), pull.str("title"), pull.strOrNull("body").orEmpty(), pull.str("state"),
            pull["head"].obj().str("ref"), pull["head"].obj().str("sha"), pull["base"].obj().str("ref"),
            pull.strOrNull("merged_at") != null, (pull["mergeable"] as? JsonPrimitive)?.booleanOrNull,
            pull.bool("draft"), pull.str("html_url")
        )
    }

    private fun commit(element: JsonElement): Commit {
        val commit = element.obj()["commit"].obj()
        val author = commit["author"].obj()
        return Commit(element.obj().str("sha"), commit.str("message"), author.str("name"), author.str("date"))
    }

    private fun issue(element: JsonElement): Issue {
        val issue = element.obj()
        return Issue(
            issue.long("number").toInt(), issue.str("title"), issue.strOrNull("body").orEmpty(), issue.str("state"),
            issue["user"].obj().str("login"), issue.long("comments").toInt(), issue.str("html_url")
        )
    }

    private fun release(element: JsonElement): Release {
        val release = element.obj()
        return Release(
            release.long("id"), release.str("tag_name"), release.strOrNull("name").orEmpty(), release.strOrNull("body").orEmpty(),
            release.bool("draft"), release.bool("prerelease"), release.str("html_url"),
            release["assets"].arr().map { ReleaseAsset(it.obj().long("id"), it.obj().str("name"), it.obj().long("size")) }
        )
    }

    private fun JsonElement?.obj(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonElement?.arr(): List<JsonElement> = this as? JsonArray ?: emptyList()
    private fun JsonObject.strOrNull(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.str(name: String): String = strOrNull(name).orEmpty()
    private fun JsonObject.long(name: String): Long = (this[name] as? JsonPrimitive)?.longOrNull ?: 0L
    private fun JsonObject.bool(name: String): Boolean = (this[name] as? JsonPrimitive)?.booleanOrNull ?: false

    companion object {
        const val PUBLIC_API = "https://api.github.com"
        const val MAX_TEXT_BYTES = 1_000_000L
        private const val MAX_PAGES = 10

        /** Null when the bytes are not UTF-8 text. */
        fun decodeText(bytes: ByteArray): String? {
            if (bytes.take(8_000).any { it == 0.toByte() }) return null
            return runCatching {
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            }.getOrNull()
        }

        /** Paths come from a model; a commit must not reach outside the tree or into .git. */
        fun isSafePath(path: String): Boolean =
            path.isNotBlank() && !path.startsWith("/") && '\\' !in path && path.none { it.isISOControl() } &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." || it.equals(".git", ignoreCase = true) }
    }
}
