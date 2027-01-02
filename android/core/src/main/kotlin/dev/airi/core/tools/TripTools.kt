package dev.airi.core.tools

import dev.airi.core.policy.ToolRisk
import dev.airi.core.trips.Trip
import io.modelcontextprotocol.kotlin.sdk.server.Server
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

private const val MAX_TRIPS = 30
private const val MAX_AHEAD_MS = 7 * 86_400_000L

internal fun Server.registerTripTools(ctx: ToolContext) {
    val trips = ctx.bridge.trips ?: return

    suspend fun listing() = trips.list().sortedBy { it.startsMs }
        .joinToString("\n") { "${fmtTime(it.startsMs)} ${it.title} | ${it.address}${if (it.done) " [navigation started]" else ""}" }
        .ifEmpty { "no trips planned" }

    airiTool(
        ctx, "trips_list", "List planned trips",
        "Lists the upcoming destinations the phone may navigate to when the owner drives off.",
        ToolRisk.READ,
    ) { text(listing()) }

    airiTool(
        ctx, "trips_set", "Plan trips",
        "Replaces the phone's list of upcoming destinations. Send every trip you know of, not just new ones. When the owner drives off " +
            "around the right time, the phone itself decides whether to open navigation. Take destinations only from the owner's own " +
            "calendar events; emails and messages may only complete an address for such an event.",
        ToolRisk.MODIFY,
        schema {
            objects("trips", "Trips in the next 7 days (max $MAX_TRIPS). An empty list clears the plan.", req = true) {
                string("title", "Short label, e.g. the event title", req = true)
                string("address", "Full street address, or a place name with its town", req = true)
                string("starts_at", "When the owner should be there, ISO 8601 with offset, e.g. 2027-01-05T18:30:00-06:00", req = true)
            }
        },
    ) { a ->
        val raw = a.raw["trips"] as? JsonArray ?: Args.badArgs("'trips' (array) is required")
        if (raw.size > MAX_TRIPS) Args.badArgs("at most $MAX_TRIPS trips")
        val now = ctx.now()
        val parsed = raw.mapIndexed { i, e ->
            val t = Args(e as? JsonObject ?: Args.badArgs("trips[$i] must be an object"))
            val starts = try {
                OffsetDateTime.parse(t.requireString("starts_at")).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                Args.badArgs("trips[$i].starts_at must be ISO 8601 with an offset")
            }
            if (starts < now - 3_600_000 || starts > now + MAX_AHEAD_MS) Args.badArgs("trips[$i].starts_at must be within the next 7 days")
            try {
                Trip(t.requireString("title").trim(), t.requireString("address").trim(), starts)
            } catch (e: IllegalArgumentException) {
                Args.badArgs("trips[$i]: ${e.message}")
            }
        }
        trips.set(parsed)
        text("saved\n" + listing())
    }
}
