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
import android.content.res.Configuration
import java.util.Locale

internal object RequestLanguage {
    const val EXTRA = "apps.mosaicos.tabiti.REQUEST_LANGUAGE"

    fun system(context: Context): String =
        if (context.resources.configuration.locales[0].language == "hu") "hu" else "en"

    fun context(base: Context, language: String): Context =
        base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(if (language == "hu") "hu" else "en"))
        })
}
