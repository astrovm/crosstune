package com.astrovm.crosstune

import org.json.JSONArray
import org.json.JSONObject

/** The objects in this list, skipping anything else in it; none when there's no list. */
internal fun JSONArray?.objects(): List<JSONObject> = this?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }.orEmpty()

/** Each item in this list as text, empty for JSON's null, which [JSONArray.optString] reads as "null"; none when there's no list. */
internal fun JSONArray?.strings(): List<String> = this?.let { array -> (0 until array.length()).map { if (array.isNull(it)) "" else array.optString(it) } }.orEmpty()

/** The text at [key], when it's text with something in it; null for none, an empty one or JSON's null. */
internal fun JSONObject.nonBlankString(key: String): String? = (opt(key) as? String)?.takeIf(String::isNotBlank)

/** What's at [key] as text; empty for none, or for JSON's null, which [JSONObject.optString] reads as "null". */
internal fun JSONObject.textAt(key: String): String = if (isNull(key)) "" else optString(key)

/** A positive number, including numeric text as [JSONObject.optLong] reads it. */
internal fun JSONObject.positiveLong(key: String): Long? = optLong(key).takeIf { it > 0 }
