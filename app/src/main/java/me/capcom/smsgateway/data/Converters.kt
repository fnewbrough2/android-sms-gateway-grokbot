package me.capcom.smsgateway.data

import androidx.room.TypeConverter
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import java.text.ParsePosition
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Date
import java.util.Locale

class Converters {
    private val gson = GsonBuilder().setDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").create()

    @TypeConverter
    fun listToString(value: List<String>?): String? {
        return value?.let { gson.toJson(it) }
    }

    @TypeConverter
    fun listFromString(value: String?): List<String>? {
        return value?.let { gson.fromJson(it, Array<String>::class.java).toList() }
    }

    @TypeConverter
    fun dateToString(value: Date?): String? {
        return value?.let { DATE_FORMAT.format(it.toInstant()) }
    }

    @TypeConverter
    fun dateFromString(value: String?): Date? {
        if (value == null) return null
        return try {
            Date.from(Instant.from(PARSER.parse(value.trim(), ParsePosition(0))))
        } catch (_: RuntimeException) {
            // It must not escape into LiveData.
            null
        }
    }

    @TypeConverter
    fun jsonToString(value: JsonElement?): String? {
        return value?.let { gson.toJson(it) }
    }

    @TypeConverter
    fun stringToJson(value: String?): JsonElement? {
        return value?.let { gson.fromJson(it, JsonElement::class.java) }
    }

    companion object {
        private val DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                .withZone(ZoneOffset.UTC)

        /**
         * Also reads what older versions and migrations wrote: without milliseconds, zone or time,
         * or with a space instead of the T. Without a zone it is GMT.
         */
        private val PARSER: DateTimeFormatter = DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd[['T'][' ']HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
            .appendPattern("[XXX][XX]]")
            .parseDefaulting(ChronoField.HOUR_OF_DAY, 0)
            .toFormatter(Locale.US)
            .withZone(ZoneOffset.UTC)
    }
}
