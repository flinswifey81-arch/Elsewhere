package com.example.phone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val organizerClock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
internal fun PhoneCalendarPage(
    scope: PhoneOrganizerScope,
    narrativeNow: LocalDateTime? = null,
    initialEventId: String? = null
) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { PhoneOrganizerStore(context) }
    val jobs = rememberCoroutineScope()
    val initial = remember(store, scope) { runCatching { store.read(scope) } }
    var data by remember(initial) { mutableStateOf(initial.getOrNull() ?: PhoneOrganizerData(scope)) }
    val initialEvent = remember(scope, initialEventId) { data.events.firstOrNull { it.id == initialEventId } }
    val effectiveNow = narrativeNow ?: data.fictionalNow
    val initialDate = initialEvent?.date ?: effectiveNow?.toLocalDate() ?: data.events.minOfOrNull { it.date }
    var monthText by rememberSaveable(scope.storyId, scope.personaId) {
        mutableStateOf(initialDate?.let(YearMonth::from)?.toString().orEmpty())
    }
    var selectedDayText by rememberSaveable(scope.storyId, scope.personaId) { mutableStateOf(initialDate?.toString().orEmpty()) }
    var agenda by rememberSaveable(scope.storyId, scope.personaId) { mutableStateOf(initialDate == null) }
    var jump by remember(scope) { mutableStateOf(false) }
    var clockEditor by remember(scope) { mutableStateOf(false) }
    var editing by remember(scope, initialEventId) {
        mutableStateOf<Pair<PhoneCalendarEvent?, LocalDate?>?>(initialEvent?.let { it to it.date })
    }
    var deletion by remember(scope) { mutableStateOf<PhoneCalendarEvent?>(null) }
    var error by remember(scope) { mutableStateOf(initial.exceptionOrNull()?.message) }
    var busy by remember(scope) { mutableStateOf(false) }
    val month = runCatching { YearMonth.parse(monthText) }.getOrNull()
    val selectedDay = runCatching { LocalDate.parse(selectedDayText) }.getOrNull()
    val sorted = data.events.sortedWith(compareBy<PhoneCalendarEvent>({ it.date }, { it.start ?: LocalTime.MIN }, { it.id }))
    val shown = when {
        agenda -> sorted
        selectedDay != null -> sorted.filter { it.date == selectedDay }
        month != null -> sorted.filter { YearMonth.from(it.date) == month }
        else -> emptyList()
    }

    fun change(action: suspend () -> PhoneOrganizerData, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        jobs.launch {
            try {
                data = action()
                after()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not save the event."
            } finally {
                busy = false
            }
        }
    }
    fun selectMonth(value: YearMonth) {
        monthText = value.toString()
        selectedDayText = ""
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Calendar", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            FilledTonalButton(onClick = {
                error = null
                editing = null to (selectedDay ?: effectiveNow?.toLocalDate()?.takeIf { YearMonth.from(it) == month }
                    ?: month?.atDay(1))
            }, enabled = !busy && initial.isSuccess) { Text("New event") }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (effectiveNow == null) "No fictional time set. Reminders are paused."
                else "Story time: ${effectiveNow.toLocalDate()} · ${effectiveNow.toLocalTime().format(organizerClock)}",
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium
            )
            if (narrativeNow == null) TextButton(onClick = { error = null; clockEditor = true }, enabled = !busy && initial.isSuccess) {
                Text("Set story time")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !agenda, onClick = { agenda = false }, label = { Text("Month") })
            FilterChip(selected = agenda, onClick = { agenda = true }, label = { Text("Agenda") })
            if (!agenda) TextButton(onClick = { jump = true }) { Text("Go to month") }
        }
        if (editing == null && deletion == null && !clockEditor) OrganizerError(error)
        LazyColumn(Modifier.weight(1f).testTag("phone_calendar_events"), verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)) {
            if (!agenda) item {
                if (month == null) Text("Choose a fictional month or add an event to get started.")
                else CalendarMonth(
                    month = month, selectedDay = selectedDay, storyDate = effectiveNow?.toLocalDate(),
                    datesWithEvents = sorted.mapTo(mutableSetOf()) { it.date },
                    onMonth = ::selectMonth,
                    onDay = { selectedDayText = if (selectedDay == it) "" else it.toString() }
                )
            }
            item {
                Text(if (agenda) "Agenda" else selectedDay?.toString() ?: "This month",
                    style = MaterialTheme.typography.titleMedium)
            }
            if (shown.isEmpty()) item { Text("No events here.") }
            items(shown, key = { it.id }) { event ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(event.title, style = MaterialTheme.typography.titleMedium)
                        Text(eventCaption(event), style = MaterialTheme.typography.labelMedium)
                        if (event.description.isNotBlank()) Text(event.description, maxLines = 3)
                        if (event.location.isNotBlank()) Text("Location: ${event.location}", maxLines = 2)
                        if (event.participants.isNotBlank()) Text("Participants: ${event.participants}", maxLines = 2)
                        Row {
                            TextButton(onClick = { error = null; editing = event to event.date }, enabled = !busy) { Text("Edit") }
                            TextButton(onClick = { error = null; deletion = event }, enabled = !busy) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
    if (clockEditor) {
        PhoneCalendarClockEditor(effectiveNow, busy, error, onClose = { if (!busy) clockEditor = false },
            onSave = { value ->
                val revision = store.captureRevision()
                change({ store.setFictionalNow(scope, value, revision) }) {
                    value?.let {
                        selectMonth(YearMonth.from(it))
                        selectedDayText = it.toLocalDate().toString()
                    }
                    clockEditor = false
                }
            })
    }
    if (jump) {
        var entry by remember(month) { mutableStateOf(month?.toString().orEmpty()) }
        val parsed = runCatching { YearMonth.parse(entry.trim()) }.getOrNull()?.takeIf { it.year in 1..9999 }
        PhoneEditorOverlay(
            onDismissRequest = { jump = false }, title = { Text("Go to fictional month") },
            text = { OutlinedTextField(entry, { entry = it }, singleLine = true, label = { Text("YYYY-MM") }) },
            confirmButton = {
                TextButton(onClick = { parsed?.let(::selectMonth); jump = false }, enabled = parsed != null) { Text("Go") }
            },
            dismissButton = { TextButton(onClick = { jump = false }) { Text("Cancel") } }
        )
    }
    editing?.let { (event, defaultDate) ->
        PhoneCalendarEditor(event, defaultDate, busy, error, onClose = { if (!busy) { editing = null; error = null } },
            onSave = { updated ->
                val revision = store.captureRevision()
                change({ store.saveEvent(scope, updated, revision) }) {
                    selectMonth(YearMonth.from(updated.date))
                    selectedDayText = updated.date.toString()
                    editing = null
                }
            })
    }
    deletion?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!busy) { deletion = null; error = null } },
            title = { Text("Delete event?") },
            text = { Column { Text(item.title); OrganizerError(error) } },
            confirmButton = {
                TextButton(onClick = {
                    val revision = store.captureRevision()
                    change({ store.deleteEvent(scope, item.id, revision) }) { deletion = null }
                }, enabled = !busy) { Text("Delete event") }
            },
            dismissButton = { TextButton(onClick = { deletion = null; error = null }, enabled = !busy) { Text("Cancel") } }
        )
    }
}


@Composable
private fun PhoneCalendarClockEditor(
    current: LocalDateTime?, busy: Boolean, error: String?,
    onClose: () -> Unit, onSave: (LocalDateTime?) -> Unit
) {
    var date by rememberSaveable { mutableStateOf(current?.toLocalDate()?.toString().orEmpty()) }
    var time by rememberSaveable { mutableStateOf(current?.toLocalTime()?.format(organizerClock).orEmpty()) }
    val parsedDate = runCatching { LocalDate.parse(date.trim()) }.getOrNull()?.takeIf { it.year in 1..9999 }
    val parsedTime = parseOrganizerTime(time)
    PhoneEditorOverlay(
        onDismissRequest = onClose,
        title = { Text("Set fictional time") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Set the date and time in this Story. This clock does not use or change your device time.")
                CalendarField(date, { date = it }, "Date (YYYY-MM-DD)", 10, "phone_calendar_clock_date")
                CalendarField(time, { time = it }, "Time (HH:mm)", 5, "phone_calendar_clock_time")
                if (current != null) TextButton(onClick = { onSave(null) }, enabled = !busy) { Text("Clear fictional time") }
                OrganizerError(error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (parsedDate != null && parsedTime != null) onSave(parsedDate.atTime(parsedTime))
            }, enabled = !busy && parsedDate != null && parsedTime != null) { Text("Set time") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") } }
    )
}

@Composable
private fun CalendarMonth(
    month: YearMonth, selectedDay: LocalDate?, storyDate: LocalDate?, datesWithEvents: Set<LocalDate>,
    onMonth: (YearMonth) -> Unit, onDay: (LocalDate) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onMonth(month.minusMonths(1)) }, enabled = month > YearMonth.of(1, 1)) { Text("Previous") }
            Text(month.toString(), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { onMonth(month.plusMonths(1)) }, enabled = month < YearMonth.of(9999, 12)) { Text("Next") }
        }
        Row(Modifier.fillMaxWidth()) {
            listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su").forEach {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(it, style = MaterialTheme.typography.labelSmall) }
            }
        }
        val offset = month.atDay(1).dayOfWeek.value - 1
        repeat((offset + month.lengthOfMonth() + 6) / 7) { row ->
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { col ->
                    val day = row * 7 + col - offset + 1
                    if (day !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f).height(48.dp))
                    else {
                        val date = month.atDay(day)
                        val hasEvent = date in datesWithEvents
                        Surface(
                            onClick = { onDay(date) },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("phone_calendar_day_$date"),
                            selected = date == selectedDay,
                            shape = MaterialTheme.shapes.medium,
                            color = when (date) {
                                selectedDay -> MaterialTheme.colorScheme.primaryContainer
                                storyDate -> MaterialTheme.colorScheme.secondaryContainer
                                else -> MaterialTheme.colorScheme.surface
                            }
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Text(day.toString(), style = MaterialTheme.typography.bodyMedium)
                                if (hasEvent) Text("•", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneCalendarEditor(
    event: PhoneCalendarEvent?, defaultDate: LocalDate?, busy: Boolean, error: String?, onClose: () -> Unit,
    onSave: (PhoneCalendarEvent) -> Unit
) {
    var title by rememberSaveable(event?.id) { mutableStateOf(event?.title.orEmpty()) }
    var description by rememberSaveable(event?.id) { mutableStateOf(event?.description.orEmpty()) }
    var location by rememberSaveable(event?.id) { mutableStateOf(event?.location.orEmpty()) }
    var participants by rememberSaveable(event?.id) { mutableStateOf(event?.participants.orEmpty()) }
    var date by rememberSaveable(event?.id) { mutableStateOf((event?.date ?: defaultDate)?.toString().orEmpty()) }
    var allDay by rememberSaveable(event?.id) { mutableStateOf(event?.start == null) }
    var start by rememberSaveable(event?.id) { mutableStateOf(event?.start?.format(organizerClock).orEmpty()) }
    var end by rememberSaveable(event?.id) { mutableStateOf(event?.end?.format(organizerClock).orEmpty()) }
    var lead by rememberSaveable(event?.id) { mutableStateOf(event?.reminderMinutes?.toString().orEmpty()) }
    var fieldError by remember(event?.id) { mutableStateOf<String?>(null) }
    PhoneEditorOverlay(
        onDismissRequest = onClose,
        title = { Text(if (event == null) "New event" else "Edit event") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CalendarField(title, { title = it }, "Title", PhoneOrganizerStore.MAX_TITLE, "phone_calendar_title")
                CalendarField(date, { date = it }, "Fictional date (YYYY-MM-DD)", 10, "phone_calendar_date")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("All day", modifier = Modifier.weight(1f))
                    Switch(allDay, { allDay = it }, modifier = Modifier.testTag("phone_calendar_all_day"))
                }
                if (!allDay) {
                    CalendarField(start, { start = it }, "Start (HH:mm)", 5, "phone_calendar_start")
                    CalendarField(end, { end = it }, "End (HH:mm, optional)", 5, "phone_calendar_end")
                }
                CalendarField(location, { location = it }, "Location (optional)", 240, "phone_calendar_location")
                CalendarField(participants, { participants = it }, "Participants (optional)", 500, "phone_calendar_participants")
                OutlinedTextField(description, { if (it.length <= PhoneOrganizerStore.MAX_BODY) description = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Description (optional)") }, minLines = 2, maxLines = 8)
                CalendarField(lead, { lead = it }, "Reminder minutes before (optional)", 5, "phone_calendar_reminder")
                Text("Use 0 for the event’s start. Reminders use the Story clock, not your device’s time.",
                    style = MaterialTheme.typography.labelSmall)
                OrganizerError(fieldError ?: error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.isNotBlank(), onClick = {
                val d = runCatching { LocalDate.parse(date.trim()) }.getOrNull()?.takeIf { it.year in 1..9999 }
                val s = if (allDay) null else parseOrganizerTime(start)
                val e = if (allDay || end.isBlank()) null else parseOrganizerTime(end)
                val minutes = lead.trim().toIntOrNull()
                fieldError = when {
                    d == null -> "Enter a valid fictional date as YYYY-MM-DD."
                    !allDay && s == null -> "Enter a valid start time as HH:mm."
                    !allDay && end.isNotBlank() && e == null -> "Enter a valid end time as HH:mm."
                    e != null && s != null && e.isBefore(s) -> "End time cannot be before the start."
                    lead.isNotBlank() && (minutes == null || minutes !in 0..10080) -> "Enter 0 to 10,080 reminder minutes."
                    else -> null
                }
                if (fieldError == null && d != null) {
                    onSave((event ?: PhoneCalendarEvent(date = d)).copy(title = title, date = d, start = s, end = e,
                        description = description, location = location, participants = participants, reminderMinutes = minutes))
                }
            }) { Text("Save event") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") } }
    )
}

private fun parseOrganizerTime(value: String): LocalTime? {
    if (!Regex("[0-9]{2}:[0-9]{2}").matches(value.trim())) return null
    return runCatching { LocalTime.parse(value.trim()) }.getOrNull()
}

private fun eventCaption(event: PhoneCalendarEvent): String = buildString {
    append(event.date)
    append(" · ")
    append(event.start?.format(organizerClock) ?: "All day")
    event.end?.let { append(" to ${it.format(organizerClock)}") }
    event.reminderMinutes?.let { append(if (it == 0) " · Reminder at start" else " · Reminder $it min before") }
}

@Composable
private fun CalendarField(value: String, set: (String) -> Unit, label: String, max: Int, tag: String) {
    OutlinedTextField(value, { if (it.length <= max) set(it) }, modifier = Modifier.fillMaxWidth().testTag(tag),
        singleLine = true, label = { Text(label) })
}
