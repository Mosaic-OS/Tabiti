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
package app.mosaicos.assistant.tools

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
    /**
     * Whether to carry the action out without waiting for a tap.
     *
     * On by default: being told to open something and getting a button instead is not an
     * assistant. Nothing here destroys anything - the worst case is landing in the wrong
     * app, which a back press undoes - so the confirming tap only ever cost a step.
     */
    val autoRun: Boolean = true,
    /**
     * True when the tool already carried the effect out itself and the effect is its own
     * feedback, so the UI should close instead of showing an answer.
     */
    val quiet: Boolean = false,
) {
    companion object {
        fun of(vararg pairs: Pair<String, Any?>): ToolResult =
            ToolResult(JSONObject().apply { pairs.forEach { put(it.first, it.second) } })

        fun failure(reason: String): ToolResult =
            ToolResult(JSONObject().put("error", reason))
    }
}

interface Tool {
    val name: String

    val description: String

    val parameters: JSONObject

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
        .put("required", required)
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
