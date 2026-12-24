package ca.sanjwad.tvplayer.stalker

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The Movie Database: trending and in-cinema lists. Accepts either a v3 API key or a
 * v4 "API Read Access Token" (the long one).
 */
class TmdbClient(private val key: String) {

    data class Hit(val title: String, val year: String, val overview: String, val backdrop: String?, val poster: String?)

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun get(path: String, vararg q: Pair<String, String>): JSONObject {
        val bearer = key.length > 40
        val url = "https://api.themoviedb.org/3/$path".toHttpUrl().newBuilder().apply {
            if (!bearer) addQueryParameter("api_key", key)
            addQueryParameter("language", "en-CA")
            q.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val req = Request.Builder().url(url).apply { if (bearer) header("Authorization", "Bearer $key") }.build()
        http.newCall(req).execute().use { r ->
            if (r.code == 401) throw IOException("TMDB didn't accept the key.")
            if (!r.isSuccessful) throw IOException("TMDB error ${r.code}")
            return JSONObject(r.body?.string().orEmpty())
        }
    }

    private fun list(path: String, pages: Int, vararg q: Pair<String, String>): List<Hit> {
        val out = mutableListOf<Hit>()
        for (p in 1..pages) {
            val res = get(path, *q, "page" to p.toString()).optJSONArray("results") ?: break
            for (i in 0 until res.length()) {
                val o = res.optJSONObject(i) ?: continue
                val img = { k: String, size: String ->
                    o.optString(k).takeIf { it.isNotBlank() && it != "null" }?.let { "https://image.tmdb.org/t/p/$size$it" }
                }
                out += Hit(
                    title = o.optString("title").ifBlank { o.optString("name") },
                    year = o.optString("release_date").ifBlank { o.optString("first_air_date") }.take(4),
                    overview = o.optString("overview"),
                    backdrop = img("backdrop_path", "w1280"),
                    poster = img("poster_path", "w342"),
                )
            }
        }
        return out
    }

    data class EpisodeInfo(val name: String, val overview: String, val still: String?, val runtime: Int)

    private val tvIds = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val seasonInfo = java.util.concurrent.ConcurrentHashMap<String, Map<Int, EpisodeInfo>>()

    /** Finds a show on TMDB from the provider's (often messy) title. */
    fun findTv(title: String, year: String): Int? {
        val clean = TitleMatch.queryName(title)
        if (clean.isBlank()) return null
        tvIds["$clean|$year"]?.let { return it }
        val res = get("search/tv", "query" to clean).optJSONArray("results") ?: return null
        val y = year.take(4).toIntOrNull()
        var best: JSONObject? = null
        for (i in 0 until res.length()) {
            val o = res.optJSONObject(i) ?: continue
            val oy = o.optString("first_air_date").take(4).toIntOrNull()
            if (best == null) best = o
            if (y != null && oy != null && abs(oy - y) <= 1) { best = o; break }
            if (TitleMatch.norm(o.optString("name")) == TitleMatch.norm(clean)) { best = o; break }
        }
        val id = best?.optInt("id")?.takeIf { it > 0 } ?: return null
        tvIds["$clean|$year"] = id
        return id
    }

    /** Episode names, descriptions, stills and runtimes for one season, keyed by episode number. */
    fun season(tvId: Int, seasonNumber: Int): Map<Int, EpisodeInfo> {
        val key = "$tvId/$seasonNumber"
        seasonInfo[key]?.let { return it }
        val eps = get("tv/$tvId/season/$seasonNumber").optJSONArray("episodes") ?: return emptyMap()
        val map = HashMap<Int, EpisodeInfo>()
        for (i in 0 until eps.length()) {
            val o = eps.optJSONObject(i) ?: continue
            val n = o.optInt("episode_number", -1).takeIf { it > 0 } ?: continue
            map[n] = EpisodeInfo(
                name = o.optString("name"),
                overview = o.optString("overview"),
                still = o.optString("still_path").takeIf { it.isNotBlank() && it != "null" }?.let { "https://image.tmdb.org/t/p/w300$it" },
                runtime = o.optInt("runtime", 0),
            )
        }
        seasonInfo[key] = map
        return map
    }

    /** The exact IMDb id ("tt1234567") of the best TMDB match for a title, or null. */
    fun imdbId(title: String, year: String, isSeries: Boolean): String? {
        val q = TitleMatch.queryName(title)
        if (q.isBlank()) return null
        val y = year.take(4)
        val res = if (isSeries) get("search/tv", "query" to q, *(if (y.isNotEmpty()) arrayOf("first_air_date_year" to y) else emptyArray()))
        else get("search/movie", "query" to q, *(if (y.isNotEmpty()) arrayOf("year" to y) else emptyArray()))
        val id = res.optJSONArray("results")?.optJSONObject(0)?.optInt("id", 0)?.takeIf { it > 0 } ?: return null
        val ext = if (isSeries) get("tv/$id/external_ids") else get("movie/$id")
        return ext.optString("imdb_id").takeIf { it.startsWith("tt") }
    }

    private val backdrops = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Already looked up: the wide picture, "" for none, or null if not asked yet. */
    fun peekBackdrop(title: String, year: String, isSeries: Boolean): String? =
        backdrops["$isSeries|${TitleMatch.queryName(title)}|${year.take(4)}"]

    /**
     * A wide scene picture for the banner: TMDB's best-rated backdrop without any text on it, or its
     * main backdrop. Providers often only have the poster cropped wide, title lettering and all.
     */
    fun backdrop(title: String, year: String, isSeries: Boolean): String? {
        val key = "$isSeries|${TitleMatch.queryName(title)}|${year.take(4)}"
        backdrops[key]?.let { return it.ifEmpty { null } }
        val id = (if (isSeries) findTv(title, year) else findMovie(title, year))
        val kind = if (isSeries) "tv" else "movie"
        val path = id?.let {
            val imgs = get("$kind/$it/images", "include_image_language" to "null").optJSONArray("backdrops")
            val best = imgs?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i) }
                .maxByOrNull { o -> o.optDouble("vote_average", 0.0) * 1000 + o.optInt("vote_count", 0) } }
            best?.optString("file_path")?.takeIf { p -> p.startsWith("/") }
                ?: get("$kind/$it").optString("backdrop_path").takeIf { p -> p.startsWith("/") }
        }
        val url = path?.let { "https://image.tmdb.org/t/p/w1280$it" }
        backdrops[key] = url.orEmpty()
        return url
    }

    private val runtimes = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Length in minutes: a movie's running time, or a show's usual episode length. 0 = unknown. */
    fun runtime(title: String, year: String, isSeries: Boolean): Int {
        val q = TitleMatch.queryName(title)
        if (q.isBlank()) return 0
        val key = "$isSeries|$q|${year.take(4)}"
        runtimes[key]?.let { return it }
        // Same careful matching as About and Cast, so the length belongs to the right title.
        val id = (if (isSeries) findTv(title, year) else findMovie(title, year)) ?: return 0
        val mins = if (isSeries) {
            val o = get("tv/$id")
            o.optJSONArray("episode_run_time")?.optInt(0, 0)?.takeIf { it > 0 }
                ?: o.optJSONObject("last_episode_to_air")?.optInt("runtime", 0) ?: 0
        } else get("movie/$id").optInt("runtime", 0)
        runtimes[key] = mins
        return mins
    }

    /** TMDB's average score for the best match of a title, or null. */
    fun score(title: String, year: String, isSeries: Boolean): Double? {
        val q = TitleMatch.queryName(title)
        if (q.isBlank()) return null
        val y = year.take(4)
        val res = if (isSeries) get("search/tv", "query" to q, *(if (y.isNotEmpty()) arrayOf("first_air_date_year" to y) else emptyArray()))
        else get("search/movie", "query" to q, *(if (y.isNotEmpty()) arrayOf("year" to y) else emptyArray()))
        val o = res.optJSONArray("results")?.optJSONObject(0) ?: return null
        if (o.optInt("vote_count", 0) < 10) return null
        return o.optDouble("vote_average", 0.0).takeIf { it > 0 }
    }

    // ---------- cast & filmographies ----------

    data class CastMember(val personId: Int, val name: String, val role: String, val photo: String?)
    data class Credit(
        val title: String, val year: String, val isSeries: Boolean, val role: String,
        val poster: String?, val backdrop: String?, val overview: String, val popularity: Double,
    )
    data class Person(
        val id: Int, val name: String, val bio: String, val born: String, val died: String,
        val place: String, val photo: String?, val knownFor: String, val credits: List<Credit>,
    )

    private fun img(o: JSONObject, k: String, size: String) =
        o.optString(k).takeIf { it.isNotBlank() && it != "null" }?.let { "https://image.tmdb.org/t/p/$size$it" }

    private val movieIds = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Finds a movie on TMDB from the provider's title. */
    fun findMovie(title: String, year: String): Int? {
        val clean = TitleMatch.queryName(title)
        if (clean.isBlank()) return null
        movieIds["$clean|$year"]?.let { return it }
        val y = year.take(4)
        var res = get("search/movie", "query" to clean, *(if (y.isNotEmpty()) arrayOf("year" to y) else emptyArray()))
            .optJSONArray("results")
        if ((res == null || res.length() == 0) && y.isNotEmpty()) res = get("search/movie", "query" to clean).optJSONArray("results")
        val id = res?.optJSONObject(0)?.optInt("id", 0)?.takeIf { it > 0 } ?: return null
        movieIds["$clean|$year"] = id
        return id
    }

    private val castCache = java.util.concurrent.ConcurrentHashMap<String, List<CastMember>>()

    /** Main cast (and director/creator) of a movie or show, best-known first. */
    fun cast(title: String, year: String, isSeries: Boolean): List<CastMember> {
        val id = (if (isSeries) findTv(title, year) else findMovie(title, year)) ?: return emptyList()
        val key = "${if (isSeries) "tv" else "movie"}/$id"
        castCache[key]?.let { return it }
        val out = mutableListOf<CastMember>()
        if (isSeries) {
            val js = get("tv/$id/aggregate_credits")
            js.optJSONArray("cast")?.let { arr ->
                for (i in 0 until minOf(arr.length(), 30)) {
                    val o = arr.optJSONObject(i) ?: continue
                    val role = o.optJSONArray("roles")?.optJSONObject(0)?.optString("character").orEmpty()
                    out += CastMember(o.optInt("id"), o.optString("name"), role, img(o, "profile_path", "w185"))
                }
            }
            runCatching {
                get("tv/$id").optJSONArray("created_by")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
                        out += CastMember(o.optInt("id"), o.optString("name"), "Creator", img(o, "profile_path", "w185"))
                    }
                }
            }
        } else {
            val js = get("movie/$id/credits")
            js.optJSONArray("cast")?.let { arr ->
                for (i in 0 until minOf(arr.length(), 30)) {
                    val o = arr.optJSONObject(i) ?: continue
                    out += CastMember(o.optInt("id"), o.optString("name"), o.optString("character"), img(o, "profile_path", "w185"))
                }
            }
            js.optJSONArray("crew")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("job") == "Director")
                        out += CastMember(o.optInt("id"), o.optString("name"), "Director", img(o, "profile_path", "w185"))
                }
            }
        }
        return out.filter { it.personId > 0 }.distinctBy { it.personId to it.role }.also { castCache[key] = it }
    }

    private val people = java.util.concurrent.ConcurrentHashMap<Int, Person>()

    /** An actor's or director's details and every film and show they're in, best-known first. */
    data class PersonHit(val id: Int, val name: String, val photo: String?, val knownFor: String)

    /** Actors, directors etc. whose name matches, best-known first (only people with a photo and some fame). */
    fun searchPeople(q: String): List<PersonHit> {
        val res = get("search/person", "query" to q).optJSONArray("results") ?: return emptyList()
        return (0 until res.length()).mapNotNull { res.optJSONObject(it) }
            .filter { it.optDouble("popularity", 0.0) >= 1.0 && it.optString("profile_path").let { p -> p.isNotBlank() && p != "null" } }
            .sortedByDescending { it.optDouble("popularity", 0.0) }
            .take(12)
            .map { o ->
                val kf = o.optJSONArray("known_for")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { k -> k.optString("title").ifBlank { k.optString("name") } } }
                        .filter { it.isNotBlank() }.take(2).joinToString(", ")
                }.orEmpty()
                PersonHit(o.optInt("id"), o.optString("name"), "https://image.tmdb.org/t/p/w185" + o.optString("profile_path"), kf)
            }
    }

    fun person(personId: Int): Person {
        people[personId]?.let { return it }
        val o = get("person/$personId", "append_to_response" to "combined_credits")
        val cc = o.optJSONObject("combined_credits")
        val credits = mutableListOf<Credit>()
        val directing = o.optString("known_for_department") == "Directing"
        fun add(arr: org.json.JSONArray?, crew: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val tv = c.optString("media_type") == "tv"
                if (crew && c.optString("job") !in setOf("Director", "Creator", "Executive Producer")) continue
                if (crew && c.optString("job") == "Executive Producer" && !tv) continue
                val role = if (crew) c.optString("job") else c.optString("character")
                // Skip talk shows, awards and "Himself" appearances: not what you're looking for here.
                val ids = c.optJSONArray("genre_ids")
                val genres = if (ids == null) emptySet() else (0 until ids.length()).map { ids.optInt(it) }.toSet()
                if (10767 in genres || 10763 in genres || 99 in genres && tv) continue
                if (Regex("^(him|her|them)self\\b|^self\\b|narrator \\(voice\\)$", RegexOption.IGNORE_CASE).containsMatchIn(role)) continue
                credits += Credit(
                    title = c.optString("title").ifBlank { c.optString("name") },
                    year = c.optString("release_date").ifBlank { c.optString("first_air_date") }.take(4),
                    isSeries = tv,
                    role = role,
                    poster = img(c, "poster_path", "w342"),
                    backdrop = img(c, "backdrop_path", "w1280"),
                    overview = c.optString("overview"),
                    popularity = c.optDouble("popularity", 0.0) + c.optInt("vote_count", 0) / 200.0,
                )
            }
        }
        add(cc?.optJSONArray("cast"), crew = false)
        if (directing) add(cc?.optJSONArray("crew"), crew = true)
        val p = Person(
            id = personId,
            name = o.optString("name"),
            bio = o.optString("biography"),
            born = o.optString("birthday").takeIf { it != "null" }.orEmpty(),
            died = o.optString("deathday").takeIf { it != "null" }.orEmpty(),
            place = o.optString("place_of_birth").takeIf { it != "null" }.orEmpty(),
            photo = img(o, "profile_path", "h632"),
            knownFor = o.optString("known_for_department"),
            credits = credits.filter { it.title.isNotBlank() }
                .groupBy { "${TitleMatch.norm(it.title)}|${it.isSeries}" }
                .map { (_, g) -> g.maxBy { it.popularity }.copy(role = g.map { it.role }.filter { it.isNotBlank() }.distinct().joinToString(" / ")) }
                .sortedByDescending { it.popularity },
        )
        people[personId] = p
        return p
    }

    // ---------- "About this film" ----------

    data class About(
        val tmdbId: Int, val isSeries: Boolean, val title: String, val tagline: String, val overview: String,
        val released: String, val runtime: Int, val certification: String, val genres: List<String>,
        val studios: List<String>, val budget: Long, val revenue: Long, val imdbId: String?,
        val trailer: String?, val collectionName: String?, val collection: List<Credit>, val similar: List<Credit>,
        val backdrop: String?, val poster: String?,
        // TV only
        val networks: List<String> = emptyList(), val creators: List<String> = emptyList(),
        val seasons: Int = 0, val episodes: Int = 0, val status: String = "", val lastAired: String = "",
    )

    private val abouts = java.util.concurrent.ConcurrentHashMap<String, About>()

    private fun credits(arr: org.json.JSONArray?, tv: Boolean): List<Credit> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { c ->
            Credit(
                title = c.optString("title").ifBlank { c.optString("name") },
                year = c.optString("release_date").ifBlank { c.optString("first_air_date") }.take(4),
                isSeries = tv, role = "",
                poster = img(c, "poster_path", "w342"), backdrop = img(c, "backdrop_path", "w1280"),
                overview = c.optString("overview"), popularity = c.optDouble("popularity", 0.0),
            )
        }.filter { it.title.isNotBlank() }
    }

    private fun trailerKey(videos: JSONObject?): String? {
        val arr = videos?.optJSONArray("results") ?: return null
        val vids = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("site") == "YouTube" }
        return (vids.firstOrNull { it.optString("type") == "Trailer" && it.optBoolean("official") }
            ?: vids.firstOrNull { it.optString("type") == "Trailer" }
            ?: vids.firstOrNull { it.optString("type") == "Teaser" })?.optString("key")
    }

    fun about(title: String, year: String, isSeries: Boolean): About? {
        val id = (if (isSeries) findTv(title, year) else findMovie(title, year)) ?: return null
        val cacheKey = "${if (isSeries) "tv" else "movie"}/$id"
        abouts[cacheKey]?.let { return it }
        val names = { arr: org.json.JSONArray?, k: String -> if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString(k) }.filter { it.isNotBlank() } }
        val a = if (!isSeries) {
            val o = get("movie/$id", "append_to_response" to "videos,release_dates,recommendations")
            // Canadian rating if there is one, else US.
            val cert = o.optJSONObject("release_dates")?.optJSONArray("results")?.let { arr ->
                val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                listOf("CA", "US").firstNotNullOfOrNull { cc ->
                    all.firstOrNull { it.optString("iso_3166_1") == cc }?.optJSONArray("release_dates")?.let { rd ->
                        (0 until rd.length()).mapNotNull { rd.optJSONObject(it)?.optString("certification") }.firstOrNull { it.isNotBlank() }
                    }
                }
            }.orEmpty()
            val coll = o.optJSONObject("belongs_to_collection")
            val parts = coll?.optInt("id")?.takeIf { it > 0 }?.let { cid ->
                runCatching { credits(get("collection/$cid").optJSONArray("parts"), false).sortedBy { it.year.ifBlank { "9999" } } }.getOrNull()
            }.orEmpty()
            About(
                tmdbId = id, isSeries = false, title = o.optString("title"), tagline = o.optString("tagline"),
                overview = o.optString("overview"), released = o.optString("release_date"), runtime = o.optInt("runtime"),
                certification = cert, genres = names(o.optJSONArray("genres"), "name"),
                studios = names(o.optJSONArray("production_companies"), "name").take(3),
                budget = o.optLong("budget"), revenue = o.optLong("revenue"),
                imdbId = o.optString("imdb_id").takeIf { it.startsWith("tt") },
                trailer = trailerKey(o.optJSONObject("videos")),
                collectionName = coll?.optString("name")?.takeIf { it.isNotBlank() && parts.size > 1 },
                collection = if (parts.size > 1) parts else emptyList(),
                similar = credits(o.optJSONObject("recommendations")?.optJSONArray("results"), false),
                backdrop = img(o, "backdrop_path", "w1280"), poster = img(o, "poster_path", "w342"),
            )
        } else {
            val o = get("tv/$id", "append_to_response" to "videos,content_ratings,external_ids,recommendations")
            val cert = o.optJSONObject("content_ratings")?.optJSONArray("results")?.let { arr ->
                val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                listOf("CA", "US").firstNotNullOfOrNull { cc -> all.firstOrNull { it.optString("iso_3166_1") == cc }?.optString("rating")?.takeIf { it.isNotBlank() } }
            }.orEmpty()
            val runtimes = o.optJSONArray("episode_run_time")
            About(
                tmdbId = id, isSeries = true, title = o.optString("name"), tagline = o.optString("tagline"),
                overview = o.optString("overview"), released = o.optString("first_air_date"),
                runtime = if (runtimes != null && runtimes.length() > 0) runtimes.optInt(0) else 0,
                certification = cert, genres = names(o.optJSONArray("genres"), "name"),
                studios = names(o.optJSONArray("production_companies"), "name").take(3),
                budget = 0, revenue = 0,
                imdbId = o.optJSONObject("external_ids")?.optString("imdb_id")?.takeIf { it.startsWith("tt") },
                trailer = trailerKey(o.optJSONObject("videos")),
                collectionName = null, collection = emptyList(),
                similar = credits(o.optJSONObject("recommendations")?.optJSONArray("results"), true),
                backdrop = img(o, "backdrop_path", "w1280"), poster = img(o, "poster_path", "w342"),
                networks = names(o.optJSONArray("networks"), "name"),
                creators = names(o.optJSONArray("created_by"), "name"),
                seasons = o.optInt("number_of_seasons"), episodes = o.optInt("number_of_episodes"),
                status = o.optString("status"), lastAired = o.optString("last_air_date").takeIf { it != "null" }.orEmpty(),
            )
        }
        abouts[cacheKey] = a
        return a
    }

    fun trendingMovies() = list("trending/movie/week", 3)
    fun inTheatres() = list("movie/now_playing", 3, "region" to "CA")
    fun trendingTv() = list("trending/tv/week", 3)
    fun popularTv() = list("tv/popular", 2)
}

/** Matches TMDB titles to a provider's catalogue, whose names often carry prefixes like "EN | " or "(2024)". */
object TitleMatch {
    private val prefix = Regex("^\\s*[a-z]{2,4}\\s*[|:\\-]\\s*")
    private val brackets = Regex("\\(.*?\\)|\\[.*?\\]")
    private val noise = Regex("\\b(4k|uhd|fhd|hd|sd|multi|multisub|sub|dub|eng)\\b")
    private val nonAlnum = Regex("[^a-z0-9]+")
    private val yearInName = Regex("\\((\\d{4})\\)|\\b(19|20)\\d{2}\\b$")

    private val capsPrefix = Regex("^\\s*[A-Z]{2,4}\\s*[|:\\-]\\s*")
    /** " - ENGLISH | OLD COLLECTION", " - 4K": a dash or bar followed only by capitals, digits and symbols. */
    private val capsTail = Regex("\\s+[-|–]\\s+[^a-z]*$")

    /** Drops provider tags around a name: "EN | Uncle Buck - ENGLISH | OLD COLLECTION" → "Uncle Buck". */
    fun stripTags(t: String): String {
        var s = t.replace(capsPrefix, "")
        s = s.replace(capsTail, "")
        // Anything after a spaced bar is a provider note ("Title | Old collection").
        s = s.substringBefore(" | ")
        return s.trim().ifBlank { t.trim() }
    }

    /** A search-friendly show name: drops "EN | ", brackets, years and "S01E02" bits. */
    fun queryName(t: String): String = stripTags(t)
        .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
        .replace(Regex("\\bS\\d{1,2}\\s*E\\d{1,3}\\b", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\b(19|20)\\d{2}\\s*$"), " ")
        .replace(Regex("\\s+en\\s*-\\s*all\\b.*$", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\s+"), " ").trim()

    fun norm(t: String): String = stripTags(t).lowercase()
        .replace(prefix, "").replace(brackets, " ").replace(noise, " ")
        .replace("&", " and ").replace(nonAlnum, " ").trim()
        .removePrefix("the ").trim()

    private fun yearOf(v: VodItem): Int? =
        v.year.take(4).toIntOrNull() ?: yearInName.find(v.name)?.value?.filter { it.isDigit() }?.take(4)?.toIntOrNull()

    /** Name index of the last catalogue matched against, so several rows share one (slow) build. */
    @Volatile private var lastIndex: Pair<List<VodItem>, Map<String, List<VodItem>>>? = null

    private fun indexOf(catalogue: List<VodItem>): Map<String, List<VodItem>> {
        lastIndex?.let { (cat, idx) -> if (cat === catalogue) return idx }
        val index = HashMap<String, MutableList<VodItem>>(catalogue.size)
        catalogue.forEach { index.getOrPut(norm(it.name)) { mutableListOf() }.add(it) }
        lastIndex = catalogue to index
        return index
    }

    fun match(hits: List<TmdbClient.Hit>, catalogue: List<VodItem>): List<VodItem> {
        val index = indexOf(catalogue)
        return hits.mapNotNull { h ->
            val cands = index[norm(h.title)] ?: return@mapNotNull null
            val hy = h.year.toIntOrNull()
            val pick = cands.firstOrNull { c -> val cy = yearOf(c); hy == null || cy == null || abs(cy - hy) <= 1 }
                ?: return@mapNotNull null
            pick.copy(
                description = pick.description.ifBlank { h.overview },
                backdrop = pick.backdrop ?: h.backdrop,
                poster = pick.poster ?: h.poster,
            )
        }.distinctBy { it.id }
    }
}
