package eu.kanade.tachiyomi.ui.follow

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class FollowKeyword(
    val name: String,
    val addedAt: Long,
    val isFavorite: Boolean = false,
)

enum class FollowSortOrder {
    ADDED_DESC,
    ADDED_ASC,
    NAME_ASC,
    NAME_DESC,
    RANDOM,
}

enum class FollowTitleMode {
    IN_COVER,
    BELOW,
    HIDDEN,
}

data class FollowState(
    val keywords: List<FollowKeyword> = emptyList(),
    val sourceId: Long? = null,
    val coverCount: Int = 3,
    val sortOrder: FollowSortOrder = FollowSortOrder.ADDED_DESC,
    val autoRefresh: Boolean = true,
    val titleMode: FollowTitleMode = FollowTitleMode.IN_COVER,
)

class FollowStore private constructor(context: Context) {
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    private val mutableState = MutableStateFlow(loadState())
    val state: StateFlow<FollowState> = mutableState.asStateFlow()

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY || key == null) mutableState.value = loadState()
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    @Synchronized
    fun add(name: String): Boolean = importKeywords(listOf(name)) > 0

    @Synchronized
    fun remove(name: String) {
        val trimmed = name.trim()
        update(mutableState.value.copy(keywords = mutableState.value.keywords.filterNot { it.name.equals(trimmed, ignoreCase = true) }))
    }

    @Synchronized
    fun toggleFavorite(name: String) {
        val trimmed = name.trim()
        val keywords = mutableState.value.keywords.map {
            if (it.name.equals(trimmed, ignoreCase = true)) it.copy(isFavorite = !it.isFavorite) else it
        }
        update(mutableState.value.copy(keywords = keywords))
    }

    @Synchronized
    fun importKeywords(names: Iterable<String>): Int {
        val keywords = mutableState.value.keywords.toMutableList()
        val originalSize = keywords.size
        names.forEach { input ->
            val name = input.trim()
            if (name.isNotEmpty() && keywords.none { it.name.equals(name, ignoreCase = true) }) {
                keywords.add(FollowKeyword(name, System.currentTimeMillis()))
            }
        }
        if (keywords.size != originalSize) update(mutableState.value.copy(keywords = keywords))
        return keywords.size - originalSize
    }

    @Synchronized
    fun setSourceId(sourceId: Long?) = update(mutableState.value.copy(sourceId = sourceId))

    @Synchronized
    fun setCoverCount(coverCount: Int) {
        require(coverCount > 0)
        update(mutableState.value.copy(coverCount = coverCount))
    }

    @Synchronized
    fun setSortOrder(sortOrder: FollowSortOrder) = update(mutableState.value.copy(sortOrder = sortOrder))

    @Synchronized
    fun setAutoRefresh(autoRefresh: Boolean) = update(mutableState.value.copy(autoRefresh = autoRefresh))

    @Synchronized
    fun setTitleMode(titleMode: FollowTitleMode) = update(mutableState.value.copy(titleMode = titleMode))

    private fun update(value: FollowState) {
        val keywords = JSONArray()
        value.keywords.forEach { keyword ->
            keywords.put(JSONObject().put("name", keyword.name).put("addedAt", keyword.addedAt).put("isFavorite", keyword.isFavorite))
        }
        val json = JSONObject()
            .put("keywords", keywords)
            .put("sourceId", value.sourceId ?: JSONObject.NULL)
            .put("coverCount", value.coverCount)
            .put("sortOrder", value.sortOrder.name)
            .put("autoRefresh", value.autoRefresh)
            .put("titleMode", value.titleMode.name)
        preferences.edit { putString(KEY, json.toString()) }
        mutableState.value = value
    }

    private fun loadState(): FollowState = runCatching {
        val json = JSONObject(preferences.getString(KEY, "{}") ?: "{}")
        val array = json.optJSONArray("keywords") ?: JSONArray()
        FollowState(
            keywords = List(array.length()) { index ->
                val item = array.getJSONObject(index)
                FollowKeyword(item.getString("name"), item.getLong("addedAt"), item.optBoolean("isFavorite", false))
            },
            sourceId = if (json.isNull("sourceId")) null else json.getLong("sourceId"),
            coverCount = json.optInt("coverCount", 3),
            sortOrder = FollowSortOrder.entries.firstOrNull { it.name == json.optString("sortOrder") }
                ?: FollowSortOrder.ADDED_DESC,
            autoRefresh = json.optBoolean("autoRefresh", true),
            titleMode = FollowTitleMode.entries.firstOrNull { it.name == json.optString("titleMode") }
                ?: FollowTitleMode.IN_COVER,
        )
    }.getOrDefault(FollowState())

    companion object {
        private const val KEY = "follow_state"

        @Volatile
        private var instance: FollowStore? = null

        fun get(context: Context): FollowStore = instance ?: synchronized(this) {
            instance ?: FollowStore(context).also { instance = it }
        }
    }
}
