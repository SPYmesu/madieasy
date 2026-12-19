package su.spyme.madieasy.ui.teacher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.components.LoadingIndicator
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.resolveErrorText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeacherSearchScreen(
    viewModel: TeacherSearchViewModel,
    onBack: (() -> Unit)?,
    onTeacherSelected: (ScheduleSubject.Teacher) -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("TeacherSearch")
    val teachers by viewModel.filteredTeachers.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val favorites by viewModel.favorites.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.teacherSearchTitle) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = viewModel::onSearchQueryChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text(s.teacherSearchHint) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true
            )

            when {
                isLoading -> LoadingIndicator()
                // Избранное лежит локально и от списка не зависит — прячем
                // его за ошибкой, только когда показывать больше нечего.
                error != null && favorites.isEmpty() -> {
                    Box(
                        Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = s.resolveErrorText(error),
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = viewModel::loadTeachers) { Text(s.retry) }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        if (error != null) item {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = s.resolveErrorText(error),
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center
                                )
                                TextButton(onClick = viewModel::loadTeachers) { Text(s.retry) }
                            }
                        }
                        if (favorites.isNotEmpty() && searchQuery.isBlank()) {
                            item {
                                Text(
                                    text = "★",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }
                            items(favorites, key = { "fav_" + FavoriteTeacherRepository.favKey(it) }) { teacher ->
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        // Субъект хранится целиком, поэтому из
                                        // избранного открывается и заочная половина.
                                        .clickable { onTeacherSelected(teacher) },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = teacher.displayName,
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                    }
                                }
                            }
                            item {
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                        if (teachers.isEmpty() && error == null) item {
                            su.spyme.madieasy.ui.groups.EmptyListHint(s.nothingFound)
                        }
                        // Имя не уникально: у однофамильцев с теми же инициалами оно одно.
                        items(teachers, key = { FavoriteTeacherRepository.favKey(it) }) { teacher ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clickable { onTeacherSelected(teacher) },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = teacher.displayName,
                                    modifier = Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
