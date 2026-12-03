package com.example.phone

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.example.BuildConfig
import com.example.ElsewhereApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject
import java.security.MessageDigest

/** Device-local explicit opt-in for one exact contact/Persona pair per Story chat. */
internal class ProactivePhoneSettings(context: Context) {
    data class Rule(
        val target: StoryPhoneActions.Target,
        val contactId: String,
        val enabledAt: Long,
        val lastAttempt: Long = 0,
        val lastInitiated: String? = null,
    ) {
        fun matches(target: StoryPhoneActions.Target, contact: String) =
            this.target == target && contactId == contact

        fun due(now: Long, lastThreadAt: Long?, latestId: String?): Boolean =
            now >= maxOf(enabledAt, lastThreadAt ?: enabledAt) &&
                now - maxOf(enabledAt, lastThreadAt ?: enabledAt) >= IDLE_MS &&
                now >= lastAttempt && now - lastAttempt >= DAY_MS &&
                (lastInitiated == null || lastInitiated != latestId)
    }

    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("phone_proactive_opt_in", Context.MODE_PRIVATE)

    fun current(chatId: String): Rule? = synchronized(lock) { get(chatId) }
    fun enabled(): List<Rule> = synchronized(lock) {
        preferences.all.values.mapNotNull { (it as? String)?.let(::decode) }.sortedBy { it.lastAttempt }
    }

    fun disableForDataRestore() = synchronized(lock) {
        if (preferences.all.isNotEmpty()) {
            check(preferences.edit().clear().commit()) { "Could not turn off automatic phone check-ins for restore." }
        }
        ProactivePhoneJob.sync(app)
    }

    fun configure(target: StoryPhoneActions.Target, contactId: String, enabled: Boolean, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val prior = get(target.chatId)
            if (enabled) {
                if (prior?.matches(target, contactId) != true) write(Rule(target, contactId, now))
                try {
                    ProactivePhoneJob.sync(app)
                } catch (failure: Exception) {
                    if (prior == null) preferences.edit().remove(key(target.chatId)).commit() else write(prior)
                    throw failure
                }
            } else if (prior?.matches(target, contactId) == true) {
                check(preferences.edit().remove(key(target.chatId)).commit())
                ProactivePhoneJob.sync(app)
            }
        }
    }

    fun claim(expected: Rule, now: Long, lastThreadAt: Long?, latestId: String?, automatic: Boolean): Boolean =
        synchronized(lock) {
            val fresh = get(expected.target.chatId)
            if (fresh != expected || now < expected.lastAttempt ||
                (automatic && !expected.due(now, lastThreadAt, latestId)) ||
                (!automatic && expected.lastAttempt != 0L && now - expected.lastAttempt < MANUAL_GAP_MS)) return@synchronized false
            write(expected.copy(lastAttempt = now))
            true
        }

    fun stillEnabled(expected: Rule, attempt: Long): Boolean = synchronized(lock) {
        val value = get(expected.target.chatId)
        value?.matches(expected.target, expected.contactId) == true &&
            value.enabledAt == expected.enabledAt && value.lastAttempt == attempt
    }

    fun <T> whileEnabled(expected: Rule, attempt: Long, block: () -> T): T = synchronized(lock) {
        check(stillEnabled(expected, attempt)) { "Check-ins were turned off or reassigned." }
        block()
    }

    fun recorded(expected: Rule, attempt: Long, lastMessageId: String) = synchronized(lock) {
        if (!stillEnabled(expected, attempt)) return@synchronized
        val value = get(expected.target.chatId) ?: return@synchronized
        write(value.copy(lastInitiated = lastMessageId))
    }

    private fun get(id: String) = preferences.getString(key(id), null)?.let(::decode)
    private fun write(rule: Rule) {
        val json = JSONObject().put("chat", rule.target.chatId).put("persona", rule.target.personaId)
            .put("contact", rule.contactId).put("enabled", rule.enabledAt).put("attempt", rule.lastAttempt)
            .put("latest", rule.lastInitiated)
        check(preferences.edit().putString(key(rule.target.chatId), json.toString()).commit()) {
            "Could not save the check-in setting."
        }
    }
    private fun decode(raw: String): Rule? = runCatching {
        val data = JSONObject(raw)
        Rule(StoryPhoneActions.Target(data.getString("chat"), data.getString("persona")), data.getString("contact"),
            data.getLong("enabled"), data.getLong("attempt"), data.optString("latest").takeIf(String::isNotBlank))
    }.getOrNull()

    private fun key(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        .joinToString("") { "%02x".format(it) }

    companion object {
        const val IDLE_MS = 4 * 60 * 60 * 1_000L
        const val DAY_MS = 24 * 60 * 60 * 1_000L
        const val MANUAL_GAP_MS = 30_000L
        private val lock = Any()
        val arrivals = MutableSharedFlow<Pair<StoryPhoneActions.Target, String>>(extraBufferCapacity = 8)
    }
}

/** Android decides when to run this approximate, network-constrained periodic job. */
class ProactivePhoneJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var run: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = (application as? ElsewhereApplication)?.container ?: return false
        val phone = app.storyPhone ?: return false
        val settings = ProactivePhoneSettings(this)
        run = scope.launch {
            try {
                val engine = PhoneReplyEngine(app.chatRepository, app.modelProvider, phone)
                for (rule in settings.enabled()) {
                    val pending = try {
                        phone.prepareInitiatedText(rule.target, rule.contactId, automatic = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null }
                    if (pending == null) continue
                    try {
                        engine.reply(pending)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { /* No automatic retry or private logging. */ }
                    break // At most one provider request globally per scheduled run.
                }
            } finally {
                if (isActive) withContext(Dispatchers.Main.immediate) { jobFinished(params, false) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        run?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 73015
        internal fun sync(context: Context) {
            if (BuildConfig.BUILD_TYPE != "phoneIntegration") return
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (ProactivePhoneSettings(context).enabled().isEmpty()) scheduler.cancel(JOB_ID)
            else if (scheduler.getPendingJob(JOB_ID) == null) {
                val period = 60 * 60 * 1_000L
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, ProactivePhoneJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setPeriodic(period, 20 * 60 * 1_000L)
                    .build()
                check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) {
                    "Android did not accept the check-in schedule."
                }
            }
        }
    }
}
