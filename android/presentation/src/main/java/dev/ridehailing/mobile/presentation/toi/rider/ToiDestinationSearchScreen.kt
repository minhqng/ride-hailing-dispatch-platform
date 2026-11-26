package dev.ridehailing.mobile.presentation.toi.rider

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoCatalog
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiDestinationSearchState
import dev.ridehailing.mobile.presentation.toi.ToiPlace
import dev.ridehailing.mobile.presentation.toi.ToiPlaceRow
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.geocode.ToiGeocodePlace
import kotlinx.coroutines.delay

@Composable
fun ToiDestinationSearchScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var query by rememberSaveable { mutableStateOf("") }

    val fallbackPlaces = remember {
        (ToiDemoCatalog.savedPlaces + ToiDemoCatalog.recentPlaces).distinctBy { it.title }
    }

    // Debounced OpenStreetMap lookup; cancelling the effect cancels the previous
    // query. Blank input returns to the saved-place suggestions.
    LaunchedEffect(query) {
        val text = query.trim()
        if (text.isBlank()) {
            state.searchDestinations("")
        } else {
            delay(500)
            state.searchDestinations(text)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        RideMap(
            pickup = state.pickup,
            dropoff = null,
            onMapTap = {},
            contentDescription = "Bản đồ chọn điểm đến TỚI",
            nearbyDrivers = ToiDemoData.nearbyCars,
            initialCenter = state.pickup,
            initialZoom = 14.2,
            modifier = Modifier.fillMaxSize()
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.94f),
                            Color.White.copy(alpha = 0.5f),
                            Color.Transparent
                        )
                    )
                )
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier
                    .size(44.dp)
                    .clickable { state.back() },
                shape = CircleShape,
                color = Color.White,
                shadowElevation = 5.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowBack,
                        contentDescription = "Quay lại",
                        tint = ToiBrand.Navy,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White.copy(alpha = 0.95f),
                shadowElevation = 4.dp
            ) {
                Text(
                    text = "Chọn điểm đến",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .imePadding()
        ) {
            ToiSheet {
                Column(modifier = Modifier.padding(top = 14.dp, bottom = 8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = {
                            Text(
                                text = "Nhập điểm đến của bạn",
                                color = ToiBrand.Muted
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = ToiBrand.Teal
                            )
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Xoá nội dung tìm kiếm",
                                        tint = ToiBrand.Muted
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ToiBrand.Teal,
                            unfocusedBorderColor = ToiBrand.Line,
                            focusedContainerColor = Color.White,
                            unfocusedContainerColor = Color.White,
                            cursorColor = ToiBrand.Teal
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        contentPadding = PaddingValues(bottom = 20.dp)
                    ) {
                        if (query.isBlank()) {
                            item {
                                PlaceSectionLabel(text = "Địa điểm gợi ý")
                            }
                            items(ToiDemoCatalog.savedPlaces) { place ->
                                SavedPlaceRow(
                                    place = place,
                                    onClick = { state.chooseDestination(place) }
                                )
                            }
                            item {
                                PlaceSectionLabel(
                                    text = "Gần đây",
                                    topPadding = 12.dp
                                )
                            }
                            items(ToiDemoCatalog.recentPlaces) { place ->
                                ToiPlaceRow(
                                    icon = Icons.Rounded.History,
                                    title = place.title,
                                    subtitle = place.subtitle,
                                    onClick = { state.chooseDestination(place) }
                                )
                            }
                        } else {
                            when (state.destinationSearchState) {
                                ToiDestinationSearchState.Loading -> item {
                                    SearchLoading()
                                }

                                ToiDestinationSearchState.Results -> {
                                    item {
                                        PlaceSectionLabel(text = "Kết quả từ OpenStreetMap")
                                    }
                                    items(state.destinationSearchResults) { place ->
                                        OsmPlaceRow(
                                            place = place,
                                            onClick = { state.chooseSearchDestination(place) }
                                        )
                                    }
                                }

                                ToiDestinationSearchState.Empty -> {
                                    item { EmptySearch(query = query) }
                                    item {
                                        PlaceSectionLabel(
                                            text = "Địa điểm gợi ý",
                                            topPadding = 12.dp
                                        )
                                    }
                                    items(fallbackPlaces) { place ->
                                        SavedPlaceRow(
                                            place = place,
                                            onClick = { state.chooseDestination(place) }
                                        )
                                    }
                                }

                                ToiDestinationSearchState.Error -> {
                                    item { SearchFallbackNotice() }
                                    item {
                                        PlaceSectionLabel(
                                            text = "Địa điểm gợi ý",
                                            topPadding = 12.dp
                                        )
                                    }
                                    items(fallbackPlaces) { place ->
                                        SavedPlaceRow(
                                            place = place,
                                            onClick = { state.chooseDestination(place) }
                                        )
                                    }
                                }

                                ToiDestinationSearchState.Idle -> {
                                    item {
                                        PlaceSectionLabel(text = "Địa điểm gợi ý")
                                    }
                                    items(fallbackPlaces) { place ->
                                        SavedPlaceRow(
                                            place = place,
                                            onClick = { state.chooseDestination(place) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedPlaceRow(
    place: ToiPlace,
    onClick: () -> Unit
) {
    ToiPlaceRow(
        icon = if (place.title == "Nhà") Icons.Rounded.Home else Icons.Rounded.Place,
        title = place.title,
        subtitle = place.subtitle,
        onClick = onClick
    )
}

@Composable
private fun OsmPlaceRow(
    place: ToiGeocodePlace,
    onClick: () -> Unit
) {
    ToiPlaceRow(
        icon = Icons.Rounded.Place,
        title = place.displayName,
        subtitle = "OpenStreetMap · ${place.coordinateLabel}",
        onClick = onClick
    )
}

@Composable
private fun SearchLoading() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(
            color = ToiBrand.Teal,
            strokeWidth = 2.dp,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = "Đang tìm trên OpenStreetMap…",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(start = 10.dp)
        )
    }
}

@Composable
private fun SearchFallbackNotice() {
    Text(
        text = "Không tìm được trên OpenStreetMap. Chọn một địa điểm gợi ý bên dưới.",
        style = MaterialTheme.typography.bodySmall,
        color = ToiBrand.Muted,
        modifier = Modifier.padding(vertical = 10.dp)
    )
}

@Composable
private fun PlaceSectionLabel(
    text: String,
    topPadding: Dp = 4.dp
) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ToiBrand.Muted,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(top = topPadding, bottom = 2.dp)
    )
}

@Composable
private fun EmptySearch(query: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .background(ToiBrand.Mint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(22.dp)
            )
        }
        Text(
            text = "Không tìm thấy \"$query\"",
            style = MaterialTheme.typography.titleSmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            text = "Thử tên đường, quận hoặc địa điểm khác",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}
