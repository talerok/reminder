package dev.reminder.storage

import dev.reminder.ports.*
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** Versioned, closed vocabulary. No title, file path or serialized framework intent enters DE. */
internal object WorkCodec {
    fun resource(key: Resource): String = when (key) {
        Resource.Speaker -> "speaker"
        Resource.Widget -> "widget"
        is Resource.Alarm -> "wake/${key.key.id}/${key.key.generation}"
        is Resource.Notification -> "notice/${key.key.slot.series.value}/${key.key.slot.ordinal}/${key.key.number}"
        is Resource.History -> "history/${key.slot.series.value}/${key.slot.ordinal}"
        is Resource.Erasure -> "erase/${key.series.value}"
    }

    private fun JSONObject.slot(key: SlotKey) {
        put("id", key.series.value)
        put("slot", key.ordinal)
    }

    private fun JSONObject.attempt(key: AttemptKey) {
        slot(key.slot)
        put("number", key.number)
    }

    fun encode(effect: Effect): String = JSONObject().apply {
        put("v", 1)
        when (effect) {
            is Effect.Register -> {
                put("op", "register")
                put("id", effect.record.key.id)
                put("generation", effect.record.key.generation)
                put("at", effect.record.at.toEpochMilli())
                put("mode", effect.record.mode.name)
            }
            is Effect.Cancel -> {
                put("op", "cancel")
                put("id", effect.registration.id)
                put("generation", effect.registration.generation)
            }
            is Effect.Notify -> when (val p = effect.plan) {
                is NoticePlan.Show -> {
                    put("op", "show")
                    attempt(p.target.attempt)
                    put("revision", p.target.button.revision)
                    put("at", p.target.intended.toEpochMilli())
                    put("mode", p.mode.name)
                    put("full", p.requestFullScreen)
                }
                is NoticePlan.Hide -> {
                    put("op", "hide")
                    attempt(p.attempt)
                }
            }
            is Effect.Signal -> when (val p = effect.plan) {
                is SignalPlan.Stop -> {
                    put("op", "stop")
                    put("id", p.session.id)
                    put("generation", p.session.generation)
                }
                is SignalPlan.Play -> {
                    put("op", "play")
                    put("id", p.session.id)
                    put("generation", p.session.generation)
                    val members = JSONArray()
                    for ((key, until) in p.deadlines) members.put(JSONObject().apply {
                        attempt(key)
                        put("until", until.toEpochMilli())
                    })
                    put("members", members)
                }
            }
            Effect.RefreshWidget -> put("op", "widget")
            is Effect.EraseSeries -> {
                put("op", "erase")
                put("id", effect.series.value)
            }
            is Effect.ExportHistory -> {
                put("op", "history")
                slot(effect.slot)
            }
        }
    }.toString()

    private fun JSONObject.slot() = SlotKey(SeriesKey(getString("id")), getLong("slot"))
    private fun JSONObject.attempt() = AttemptKey(slot(), getLong("number"))
    private fun JSONObject.moment(name: String) = Instant.ofEpochMilli(getLong(name))

    fun decode(encoded: String): Effect = with(JSONObject(encoded)) {
        require(getInt("v") == 1)
        fun registration() = RegistrationKey(getString("id"), getLong("generation"))
        fun session() = SessionKey(getString("id"), getLong("generation"))
        when (getString("op")) {
            "register" -> Effect.Register(RegistrationRecord(registration(), moment("at"),
                Mode.valueOf(getString("mode")), Phase.REQUESTED))
            "cancel" -> Effect.Cancel(registration())
            "stop" -> Effect.Signal(SignalPlan.Stop(session()))
            "play" -> {
                val rows = getJSONArray("members")
                val deadlines = (0 until rows.length()).associate {
                    val member = rows.getJSONObject(it)
                    member.attempt() to member.moment("until")
                }
                Effect.Signal(SignalPlan.Play(session(), deadlines))
            }
            "show" -> Effect.Notify(NoticePlan.Show(AlertTarget(attempt(), ButtonKey(slot(), getLong("revision")),
                moment("at")), NoticeMode.valueOf(getString("mode")), getBoolean("full")))
            "hide" -> Effect.Notify(NoticePlan.Hide(attempt()))
            "widget" -> Effect.RefreshWidget
            "erase" -> Effect.EraseSeries(SeriesKey(getString("id")))
            "history" -> Effect.ExportHistory(slot())
            else -> error("Unsupported outbox operation")
        }
    }
}

internal fun WorkRow.record(): PendingWork {
    val effect = WorkCodec.decode(payload)
    val owner = effect.resource()
    check(WorkCodec.resource(owner) == resource)
    return PendingWork(WorkKey(owner, generation), effect, failures, Instant.ofEpochMilli(availableMs))
}
