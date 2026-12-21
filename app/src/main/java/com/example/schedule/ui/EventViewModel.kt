package com.example.schedule.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.schedule.data.AppDb
import com.example.schedule.data.CalendarRepository
import com.example.schedule.data.CalendarState
import com.example.schedule.data.EventEntity
import com.example.schedule.data.SystemEvent
import com.example.schedule.domain.ConflictChecker
import com.example.schedule.domain.ParseResult
import com.example.schedule.domain.ScheduleParser
import com.example.schedule.domain.TimeSlot
import com.example.schedule.reminder.AlarmScheduler
import com.example.schedule.widget.WidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Состояния списка событий для экранов «Повестка» и «Добавить». */
sealed interface EventsUiState {
    data object Loading : EventsUiState
    data class Ready(val events: List<EventEntity>) : EventsUiState
    data class Error(val message: String) : EventsUiState
}

val EventsUiState.eventsOrEmpty: List<EventEntity>
    get() = (this as? EventsUiState.Ready)?.events.orEmpty()

class EventViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = AppDb.get(app).eventDao()
    private val calendar = CalendarRepository(app)

    private val eventsRefresh = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val eventsState: StateFlow<EventsUiState> = eventsRefresh
        .flatMapLatest {
            dao.observeAll()
                .map<List<EventEntity>, EventsUiState> { EventsUiState.Ready(it) }
                .catch { emit(EventsUiState.Error("Не удалось загрузить события")) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EventsUiState.Loading)

    private val _calendarState = MutableStateFlow<CalendarState>(CalendarState.Loading)
    val calendarState: StateFlow<CalendarState> = _calendarState

    fun retryEvents() {
        eventsRefresh.value += 1
    }

    fun parse(text: String): ParseResult = ScheduleParser.parse(text, ZonedDateTime.now())

    /** Ручной ввод даты и времени из карточки. */
    fun parseManualDateTime(date: String, time: String): ZonedDateTime? = runCatching {
        ZonedDateTime.of(LocalDate.parse(date.trim()), LocalTime.parse(time.trim()), ZoneId.systemDefault())
    }.getOrNull()

    /** Напоминание можно поставить только на неотрицательное число минут. */
    fun parseRemindMinutes(text: String): Int? =
        text.trim().toIntOrNull()?.takeIf { it in 0..MAX_REMIND_MINUTES }

    /** Проверка пересечений с уже сохранёнными событиями. */
    fun conflictsFor(start: ZonedDateTime, durationMillis: Long, ignoreId: Long? = null): List<TimeSlot> {
        val startMillis = start.toInstant().toEpochMilli()
        return ConflictChecker.findConflicts(
            startMillis,
            startMillis + durationMillis,
            eventsState.value.eventsOrEmpty.map {
                TimeSlot(it.id, it.title, it.startUtcMillis, it.endUtcMillis)
            },
            ignoreId = ignoreId,
        )
    }

    companion object {
        const val MAX_REMIND_MINUTES = 10_080
    }

    fun save(title: String, place: String, start: ZonedDateTime, remindMinutes: Int = 15) {
        viewModelScope.launch(Dispatchers.IO) {
            val startMs = start.toInstant().toEpochMilli()
            val draft = EventEntity(
                title = title.trim(),
                location = place.trim().ifEmpty { null },
                startUtcMillis = startMs,
                endUtcMillis = start.plusHours(1).toInstant().toEpochMilli(),
                zoneId = start.zone.id,
                remindMinutes = remindMinutes.coerceIn(0, MAX_REMIND_MINUTES),
            )
            var e = draft.copy(id = dao.insert(draft))
            // Зеркалим в системный календарь (если выдано разрешение)
            calendar.upsert(e)?.let { e = e.copy(calendarEventId = it); dao.update(e) }
            AlarmScheduler.schedule(getApplication(), e)
            WidgetUpdater.refreshNow(getApplication())
        }
    }

    fun update(old: EventEntity, title: String, place: String, start: ZonedDateTime, remindMinutes: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val duration = old.endUtcMillis - old.startUtcMillis
            val startMs = start.toInstant().toEpochMilli()
            val remind = remindMinutes.coerceIn(0, MAX_REMIND_MINUTES)
            // Сбрасываем отметку только если изменилось время события или правило напоминания.
            // Правка одного названия не должна повторно показывать уже отправленное уведомление.
            val scheduleChanged = old.startUtcMillis != startMs || old.remindMinutes != remind
            var e = old.copy(
                title = title.trim(),
                location = place.trim().ifEmpty { null },
                startUtcMillis = startMs,
                endUtcMillis = startMs + duration,
                zoneId = start.zone.id,
                remindMinutes = remind,
                notified = if (scheduleChanged) false else old.notified,
            )
            // Импортированные события не пишем обратно в чужой календарь
            if (e.source == EventEntity.SOURCE_APP) {
                calendar.upsert(e)?.let { e = e.copy(calendarEventId = it) }
            }
            dao.update(e)
            AlarmScheduler.cancel(getApplication(), e.id)
            AlarmScheduler.schedule(getApplication(), e)
            WidgetUpdater.refreshNow(getApplication())
        }
    }

    fun delete(e: EventEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            AlarmScheduler.cancel(getApplication(), e.id)
            // Из календаря удаляем только то, что создало приложение; импортированное не трогаем
            if (e.source == EventEntity.SOURCE_APP) calendar.delete(e.calendarEventId)
            dao.delete(e)
            WidgetUpdater.refreshNow(getApplication())
        }
    }

    /** Читает события системного календаря на 30 дней вперёд. */
    fun loadCalendar() {
        _calendarState.value = CalendarState.Loading
        viewModelScope.launch(Dispatchers.IO) {
            _calendarState.value = try {
                CalendarState.Ready(calendar.readUpcoming())
            } catch (_: SecurityException) {
                CalendarState.Error("Нет доступа к календарю")
            } catch (_: Exception) {
                CalendarState.Error("Не удалось прочитать календарь")
            }
        }
    }

    /** Копия события из системного календаря в приложение. */
    fun importEvent(se: SystemEvent) {
        viewModelScope.launch(Dispatchers.IO) {
            val draft = EventEntity(
                title = se.title,
                location = se.location,
                startUtcMillis = se.start,
                endUtcMillis = se.end,
                zoneId = se.timeZone ?: ZoneId.systemDefault().id,
                calendarEventId = se.eventId,
                source = EventEntity.SOURCE_CALENDAR,
            )
            val e = draft.copy(id = dao.insert(draft))
            AlarmScheduler.schedule(getApplication(), e)
            WidgetUpdater.refreshNow(getApplication())
        }
    }

    /** Записывает в календарь события приложения, которых там ещё нет (например, созданные до выдачи разрешения). */
    fun syncAllToCalendar() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.getAll()
                .filter { it.source == EventEntity.SOURCE_APP && it.calendarEventId == null }
                .forEach { e -> calendar.upsert(e)?.let { dao.update(e.copy(calendarEventId = it)) } }
            loadCalendar()
        }
    }
}
