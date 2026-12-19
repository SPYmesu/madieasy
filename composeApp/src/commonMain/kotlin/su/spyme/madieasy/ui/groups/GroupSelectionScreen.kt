package su.spyme.madieasy.ui.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.GroupChoice
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.analytics.extraOf
import su.spyme.madieasy.analytics.track
import su.spyme.madieasy.ui.components.LoadingIndicator
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.resolveErrorText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupSelectionScreen(
    viewModel: GroupSelectionViewModel,
    onSubjectSelected: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val s = LocalStrings.current
    TrackScreenView("GroupSelection")
    val role by viewModel.role.collectAsState()
    val groups by viewModel.filteredGroups.collectAsState()
    val teachers by viewModel.filteredTeachers.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                // Преподаватель выбирает себя, а не группу — заголовок под роль.
                title = { Text(if (role == SubjectRole.TEACHER) s.text("teacherSelectionTitle") else s.groupSelectionTitle) },
                navigationIcon = {
                    // Стрелки нет только при первом запуске, когда уходить
                    // отсюда ещё некуда: субъект не выбран.
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                        }
                    }
                },
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // Роль: студент выбирает группу, преподаватель — себя.
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SegmentedButton(
                    selected = role == SubjectRole.STUDENT,
                    onClick = { viewModel.setRole(SubjectRole.STUDENT) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text(s.roleStudent) }
                SegmentedButton(
                    selected = role == SubjectRole.TEACHER,
                    onClick = { viewModel.setRole(SubjectRole.TEACHER) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text(s.roleTeacher) }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = viewModel::onSearchQueryChanged,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = {
                    Text(if (role == SubjectRole.STUDENT) s.searchGroupHint else s.searchTeacherHint)
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true
            )

            when {
                isLoading -> LoadingIndicator()
                error != null -> Box(
                    Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(s.resolveErrorText(error), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = viewModel::retry) { Text(s.retry) }
                    }
                }
                role == SubjectRole.STUDENT -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    if (groups.isEmpty()) item { EmptyListHint(s.nothingFound) }
                    items(groups, key = { it.name }) { group ->
                        SubjectItem(
                            title = group.name,
                            subtitle = if (group.isExtramural) s.educationExtramural else null,
                        ) {
                            track("group_selected", screen = "GroupSelection",
                                extra = extraOf("groupName" to group.name,
                                    "extramural" to group.isExtramural))
                            viewModel.selectGroup(group)
                            onSubjectSelected()
                        }
                    }
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    if (teachers.isEmpty()) item { EmptyListHint(s.nothingFound) }
                    // Имя не уникально: у однофамильцев с теми же инициалами оно одно.
                    items(teachers, key = { FavoriteTeacherRepository.favKey(it) }) { teacher ->
                        SubjectItem(title = teacher.displayName, subtitle = null) {
                            track("teacher_selected", screen = "GroupSelection",
                                extra = extraOf("teacher" to teacher.displayName))
                            viewModel.selectTeacher(teacher)
                            onSubjectSelected()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubjectItem(title: String, subtitle: String?, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/** Заглушка пустого списка — общая для экранов выбора и поиска. */
@Composable
fun EmptyListHint(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth().padding(32.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
