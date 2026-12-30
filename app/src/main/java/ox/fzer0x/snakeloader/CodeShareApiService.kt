package ox.fzer0x.snakeloader

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.regex.Pattern

enum class CodeShareSortOrder(val label: String) {
    POPULAR("Popular"),
    LATEST("Latest"),
    NAME("A–Z")
}

data class CodeShareProject(
    val id: String = "",
    val name: String,
    val author: String,
    val slug: String,
    val description: String,
    val likes: Int = 0,
    val views: String = "",
    val fridaVersion: String = "",
    val popularityRank: Int = 0,
    val recencyRankInBucket: Int = 0
) {
    val fullSlug: String get() = "$author/$slug"
    val webUrl: String get() = "https://codeshare.frida.re/@$author/$slug/"
    val cliCommand: String get() = "frida --codeshare $author/$slug"
}

data class CodeShareProjectDetail(
    val id: String,
    val name: String,
    val author: String,
    val slug: String,
    val description: String,
    val fridaVersion: String,
    val likes: Int,
    val source: String
)

class CodeShareApiService(private val context: Context) {
    companion object {
        private const val TAG = "CodeShareApiService"
        private const val BASE_URL = "https://codeshare.frida.re"
        private const val API_BASE_URL = "$BASE_URL/api/project"
        private const val API_POPULAR_URL = "$BASE_URL/api/projects/popular"
        private const val API_SEARCH_URL = "$BASE_URL/api/projects/search"
        private const val CATALOG_CACHE_TTL_MS = 5 * 60 * 1000L
        private const val USER_AGENT = "ReShift/1.0 (Android; Frida CodeShare Browser)"
        private val SEMVER_REGEX = Regex("""(\d+)\.(\d+)\.(\d+)(?:-[\w.]+)?""")
    }

    @Volatile
    private var cachedCatalog: List<CodeShareProject>? = null

    @Volatile
    private var cacheTimestampMs: Long = 0L

    private val detailCache = mutableMapOf<String, CodeShareProjectDetail>()

    /**
     * Fetches the full CodeShare project catalog via the official JSON API.
     * Results are cached in memory for 5 minutes unless [forceRefresh] is true.
     * Falls back to HTML scraping of /browse if the JSON API is unavailable.
     */
    suspend fun fetchCatalog(forceRefresh: Boolean = false): Result<List<CodeShareProject>> {
        val now = System.currentTimeMillis()
        val cached = cachedCatalog
        if (!forceRefresh && cached != null && (now - cacheTimestampMs) < CATALOG_CACHE_TTL_MS) {
            return Result.success(cached)
        }

        return withContext(Dispatchers.IO) {
            try {
                val urlString = "$API_POPULAR_URL?limit=2000"
                Log.d(TAG, "Fetching catalog: $urlString")
                val body = httpGet(urlString)
                val projects = parseProjectsJson(body)
                if (projects.isNotEmpty()) {
                    cachedCatalog = projects
                    cacheTimestampMs = System.currentTimeMillis()
                    Log.d(TAG, "Loaded ${projects.size} projects from JSON API")
                    return@withContext Result.success(projects)
                }
            } catch (e: Exception) {
                Log.w(TAG, "JSON API catalog fetch failed, falling back to HTML: ${e.message}")
            }

            // Fallback to HTML browse page
            try {
                val html = httpGet("$BASE_URL/browse?page=1")
                val projects = parseBrowseHtml(html)
                if (projects.isNotEmpty()) {
                    cachedCatalog = projects
                    cacheTimestampMs = System.currentTimeMillis()
                    Result.success(projects)
                } else {
                    Result.failure(Exception("No projects returned from CodeShare"))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch CodeShare catalog", e)
                Result.failure(e)
            }
        }
    }

    /**
     * Searches CodeShare server-side (matches project name, description, AND JavaScript source code).
     */
    suspend fun searchProjects(query: String, limit: Int = 200): Result<List<CodeShareProject>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return fetchCatalog()

        return withContext(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(trimmed, "UTF-8")
                val urlString = "$API_SEARCH_URL?query=$encoded&limit=$limit"
                Log.d(TAG, "Searching CodeShare API: $urlString")
                val body = httpGet(urlString)
                val projects = parseProjectsJson(body)
                Log.d(TAG, "Server search returned ${projects.size} projects for '$trimmed'")
                Result.success(projects)
            } catch (e: Exception) {
                Log.e(TAG, "Server search failed for '$trimmed'", e)
                Result.failure(e)
            }
        }
    }

    /**
     * Sorts projects by the selected [CodeShareSortOrder].
     *
     * Note: CodeShare's backend orders projects by `(-likes, -created, -id)`, so within each
     * likes bucket `recencyRankInBucket` preserves exact newest-created-first ordering.
     * Combining normalized `fridaVersion` (which tracks the latest Frida release at creation/update)
     * with `recencyRankInBucket` surfaces newly created/updated scripts first.
     */
    fun sortProjects(
        projects: List<CodeShareProject>,
        sortOrder: CodeShareSortOrder
    ): List<CodeShareProject> {
        return when (sortOrder) {
            CodeShareSortOrder.POPULAR -> projects.sortedWith(
                compareByDescending<CodeShareProject> { it.likes }
                    .thenBy { it.popularityRank }
            )
            CodeShareSortOrder.LATEST -> projects.sortedWith(
                compareByDescending<CodeShareProject> { parseSemVerKey(it.fridaVersion) }
                    .thenBy { it.recencyRankInBucket }
                    .thenByDescending { it.likes }
            )
            CodeShareSortOrder.NAME -> projects.sortedBy { it.name.lowercase() }
        }
    }

    /**
     * Fetches full project details including JavaScript source code, with in-memory caching.
     */
    suspend fun fetchProjectDetail(author: String, slug: String): Result<CodeShareProjectDetail> {
        val cleanSlug = slug.substringAfterLast("/")
        val cacheKey = "$author/$cleanSlug"
        synchronized(detailCache) {
            detailCache[cacheKey]?.let { return Result.success(it) }
        }

        return fetchProjectDetails(author, cleanSlug).map { json ->
            val detail = CodeShareProjectDetail(
                id = json.optString("id"),
                name = json.optString("project_name", cleanSlug),
                author = json.optString("owner", author),
                slug = json.optString("slug", cleanSlug),
                description = json.optString("description").trim(),
                fridaVersion = normalizeFridaVersion(json.optString("frida_version")),
                likes = json.optInt("likes", 0),
                source = json.optString("source")
            )
            synchronized(detailCache) {
                detailCache[cacheKey] = detail
            }
            detail
        }
    }

    suspend fun fetchProjectDetails(author: String, slug: String): Result<JSONObject> {
        return withContext(Dispatchers.IO) {
            try {
                val cleanSlug = if (slug.contains("/")) slug.substringAfterLast("/") else slug
                val urlString = "$API_BASE_URL/$author/$cleanSlug/"
                val json = httpGet(urlString)
                Result.success(JSONObject(json))
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch project details", e)
                Result.failure(e)
            }
        }
    }

    private fun httpGet(urlString: String): String {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json, text/html;q=0.9")
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            val code = connection.responseCode
            if (code == 200) {
                return connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                throw Exception("HTTP $code: Failed to fetch CodeShare")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseProjectsJson(jsonText: String): List<CodeShareProject> {
        val array = JSONArray(jsonText)
        val projects = ArrayList<CodeShareProject>(array.length())
        val likesBucketCounter = mutableMapOf<Int, Int>()

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val author = obj.optString("owner").trim()
            val slug = obj.optString("slug").trim().substringAfterLast("/")
            val name = obj.optString("project_name").trim().ifEmpty { slug }
            if (author.isEmpty() || slug.isEmpty()) continue

            val likes = obj.optInt("likes", 0)
            val recencyRank = likesBucketCounter[likes] ?: 0
            likesBucketCounter[likes] = recencyRank + 1

            projects.add(
                CodeShareProject(
                    id = obj.optString("id"),
                    name = name,
                    author = author,
                    slug = slug,
                    description = obj.optString("description").trim(),
                    likes = likes,
                    fridaVersion = normalizeFridaVersion(obj.optString("frida_version")),
                    popularityRank = i,
                    recencyRankInBucket = recencyRank
                )
            )
        }
        return projects.distinctBy { it.fullSlug }
    }

    private fun parseBrowseHtml(html: String): List<CodeShareProject> {
        val projects = mutableListOf<CodeShareProject>()
        val articlePattern = Pattern.compile("<article>(.*?)</article>", Pattern.DOTALL or Pattern.CASE_INSENSITIVE)
        val linkPattern = Pattern.compile(
            "href\\s*=\\s*['\"](?:https://codeshare\\.frida\\.re)?/@([^/\"'\\s?]+)/([^/\"'\\s?]+)/?['\"][^>]*>(.*?)</a>",
            Pattern.DOTALL or Pattern.CASE_INSENSITIVE
        )
        val statsPattern = Pattern.compile(
            "fa-thumbs-o-up[^>]*></i>\\s*(\\d+)\\s*\\|\\s*<i[^>]*fa-eye[^>]*></i>\\s*([^<\\s]+)",
            Pattern.DOTALL or Pattern.CASE_INSENSITIVE
        )
        val descPattern = Pattern.compile("<p>(.*?)</p>", Pattern.DOTALL or Pattern.CASE_INSENSITIVE)

        val articleMatcher = articlePattern.matcher(html)
        val likesBucketCounter = mutableMapOf<Int, Int>()
        var index = 0

        while (articleMatcher.find()) {
            val block = articleMatcher.group(1) ?: continue
            val linkMatcher = linkPattern.matcher(block)
            if (!linkMatcher.find()) continue

            val author = linkMatcher.group(1)?.trim() ?: ""
            val slug = linkMatcher.group(2)?.trim() ?: ""
            val rawName = linkMatcher.group(3)?.replace(Regex("<[^>]*>"), "")?.trim() ?: ""
            if (author.isEmpty() || slug.isEmpty() || rawName.isEmpty()) continue

            var likes = 0
            var views = ""
            val statsMatcher = statsPattern.matcher(block)
            if (statsMatcher.find()) {
                likes = statsMatcher.group(1)?.toIntOrNull() ?: 0
                views = statsMatcher.group(2)?.trim() ?: ""
            }

            var description = ""
            val descMatcher = descPattern.matcher(block)
            if (descMatcher.find()) {
                description = decodeHtmlEntities(
                    (descMatcher.group(1) ?: "").replace(Regex("<[^>]*>"), "").trim()
                )
            }

            val recencyRank = likesBucketCounter[likes] ?: 0
            likesBucketCounter[likes] = recencyRank + 1

            projects.add(
                CodeShareProject(
                    name = decodeHtmlEntities(rawName),
                    author = author,
                    slug = slug,
                    description = description,
                    likes = likes,
                    views = views,
                    popularityRank = index++,
                    recencyRankInBucket = recencyRank
                )
            )
        }
        return projects.distinctBy { it.fullSlug }
    }

    internal fun normalizeFridaVersion(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val match = SEMVER_REGEX.find(raw)
        return match?.value ?: raw.trim().take(16)
    }

    internal fun parseSemVerKey(version: String): Long {
        if (version.isBlank()) return 0L
        val match = SEMVER_REGEX.find(version) ?: return 0L
        val major = match.groupValues[1].toLongOrNull() ?: 0L
        val minor = match.groupValues[2].toLongOrNull() ?: 0L
        val patch = match.groupValues[3].toLongOrNull() ?: 0L
        return major * 1_000_000L + minor * 1_000L + patch
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&quot;", "\"")
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&nbsp;", " ")
    }
}
