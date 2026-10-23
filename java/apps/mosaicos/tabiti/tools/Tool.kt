/*
 * Copyright (C) 2026 The MosaicOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package apps.mosaicos.tabiti.tools

import android.content.Context
import android.content.Intent
import org.json.JSONObject

internal fun Context.canHandle(intent: Intent): Boolean =
    packageManager.resolveActivity(intent, 0) != null

/**
 * The outcome of one tool call.
 *
 * @param action an intent the caller may offer to the user, always assembled by the tool
 *               itself from validated arguments so that model output never reaches an
 *               intent field verbatim
 */
data class ToolResult(
    val payload: JSONObject,
    val action: Intent? = null,
    val actionLabel: String? = null,
    /** Native effects still enforce their own ambiguity and request-validity gates. */
    val autoRun: Boolean = true,
    /**
     * True when the tool already carried the effect out itself and the effect is its own
     * feedback, so the UI should close instead of showing an answer.
     */
    val quiet: Boolean = false,
    val state: ToolState = if (action != null) ToolState.PENDING_EFFECT else ToolState.VALUE,
) {
    companion object {
        fun of(vararg pairs: Pair<String, Any?>): ToolResult =
            ToolResult(JSONObject().apply { pairs.forEach { put(it.first, it.second) } })

        fun failure(reason: String): ToolResult =
            ToolResult(JSONObject().put("error", reason))
    }
}

enum class ToolState { VALUE, PERMISSION_REQUIRED, PENDING_EFFECT }

interface Tool {
    val name: String

    val description: String

    val parameters: JSONObject

    val requiresTrustedInput: Boolean get() = false

    fun execute(arguments: JSONObject): ToolResult
}

// Builds a JSON Schema object without the ceremony, for use in [Tool.parameters]
fun schema(vararg properties: Triple<String, String, String>, required: List<String> = emptyList()):
        JSONObject {
    val props = JSONObject()
    properties.forEach { (propertyName, type, description) ->
        val property = JSONObject().put("type", type)
        // Every word here is prefill on the hot path, so keep only what disambiguates a
        // format or a unit; a self-explanatory parameter name needs nothing.
        if (description.isNotEmpty()) property.put("description", description)
        props.put(propertyName, property)
    }
    return JSONObject()
        .put("type", "object")
        .put("properties", props)
        .put("required", org.json.JSONArray(required))
        .put("additionalProperties", false)
}

fun JSONObject.enumValues(property: String, vararg values: String): JSONObject = apply {
    getJSONObject("properties").getJSONObject(property).put("enum", org.json.JSONArray(values))
}

internal fun Tool.legacyArguments(arguments: JSONObject): JSONObject {
    val properties = parameters.getJSONObject("properties")
    val required = parameters.optJSONArray("required") ?: org.json.JSONArray()
    val requiredKeys = (0 until required.length()).map { required.getString(it) }.toSet()
    return JSONObject().apply {
        arguments.keys().asSequence().forEach { key ->
            if (properties.has(key) && (!arguments.isNull(key) || key in requiredKeys)) {
                put(key, arguments.opt(key))
            }
        }
    }
}

internal fun Tool.validate(arguments: JSONObject): Boolean {
    // Legacy tools retain their own opt* coercions and bounds checks.
    if (!requiresTrustedInput) return true
    val properties = parameters.getJSONObject("properties")
    val required = parameters.optJSONArray("required") ?: org.json.JSONArray()
    if ((0 until required.length()).any { !arguments.has(required.getString(it)) }) return false
    return arguments.keys().asSequence().all { key ->
        val rule = properties.optJSONObject(key) ?: return@all false
        val value = arguments.opt(key)
        val typed = when (rule.getString("type")) {
            "string" -> value is String && value.length <= 512 && '\u0000' !in value
            "boolean" -> value is Boolean
            "integer" -> (value is Int || value is Long) &&
                (value as Number).toLong() in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
            "number" -> value is Number && value.toDouble().isFinite()
            else -> false
        }
        val choices = rule.optJSONArray("enum")
        typed && (choices == null || (0 until choices.length()).any { choices.opt(it) == value })
    }
}

class ToolRegistry(
    tools: List<Tool>,
    val modelLabel: String? = null,
) {
    private val byName: Map<String, Tool> = tools.associateBy { it.name }

    val tools: Collection<Tool> get() = byName.values

    fun find(name: String): Tool? = byName[name]

    fun describeForPrompt(): String = byName.values.joinToString("\n") { tool ->
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", tool.name)
                    .put("description", tool.description)
                    .put("parameters", tool.parameters)
            )
            .toString()
    }
}
