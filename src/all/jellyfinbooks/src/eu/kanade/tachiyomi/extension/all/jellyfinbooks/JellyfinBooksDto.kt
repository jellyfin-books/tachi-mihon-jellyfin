package eu.kanade.tachiyomi.extension.all.jellyfinbooks

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LoginDto(
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("SessionInfo") val sessionInfo: LoginSessionDto,
) {
    @Serializable
    data class LoginSessionDto(
        @SerialName("UserId") val userId: String,
    )
}

@Serializable
data class ItemListDto(
    @SerialName("Items") val items: List<ItemDto> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
)

@Serializable
data class ItemDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("ParentId") val parentId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("OriginalTitle") val originalTitle: String? = null,
    @SerialName("SortName") val sortName: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("PremiereDate") val premiereDate: String? = null,
    @SerialName("DateCreated") val dateCreated: String? = null,
    @SerialName("CommunityRating") val communityRating: Float? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("Tags") val tags: List<String> = emptyList(),
    @SerialName("Studios") val studios: List<NameGuidPairDto> = emptyList(),
    @SerialName("People") val people: List<PersonDto> = emptyList(),
    @SerialName("ProviderIds") val providerIds: Map<String, String> = emptyMap(),
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("ParentPrimaryImageItemId") val parentPrimaryImageItemId: String? = null,
    @SerialName("ParentPrimaryImageTag") val parentPrimaryImageTag: String? = null,
    @SerialName("UserData") val userData: UserDataDto? = null,
    @SerialName("MediaSources") val mediaSources: List<MediaSourceDto> = emptyList(),
)

@Serializable
data class NameGuidPairDto(
    @SerialName("Name") val name: String = "",
    @SerialName("Id") val id: String = "",
)

@Serializable
data class PersonDto(
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
)

@Serializable
data class UserDataDto(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long = 0,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("Played") val played: Boolean = false,
)

@Serializable
data class MediaSourceDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("Container") val container: String? = null,
)

@Serializable
data class LibraryDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String,
)

@Serializable
data class FiltersDto(
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("Tags") val tags: List<String> = emptyList(),
    @SerialName("OfficialRatings") val officialRatings: List<String> = emptyList(),
    @SerialName("Years") val years: List<Int> = emptyList(),
)

@Serializable
data class PersonListDto(
    @SerialName("Items") val items: List<PersonDto> = emptyList(),
)

data class DeviceInfo(
    val clientName: String,
    val version: String,
    val id: String,
    val name: String,
)

data class BookSeries(
    val key: String,
    val title: String,
    val books: List<ItemDto>,
)

data class FilterMeta(
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val officialRatings: List<String> = emptyList(),
    val years: List<Int> = emptyList(),
    val publishers: List<String> = emptyList(),
    val people: List<String> = emptyList(),
)
