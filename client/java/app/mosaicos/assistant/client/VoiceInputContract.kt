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
package app.mosaicos.assistant.client

import android.content.ComponentName
import android.content.Intent
import android.os.ResultReceiver


object VoiceInputContract {

    const val EXTRA_RESULT_RECEIVER = "app.mosaicos.assistant.extra.RESULT_RECEIVER"
    const val EXTRA_TRANSCRIPT = "app.mosaicos.assistant.extra.TRANSCRIPT"

    const val RESULT_OK = 0
    const val RESULT_CANCELLED = 1
    const val RESULT_UNAVAILABLE = 2

    private const val PACKAGE = "app.mosaicos.assistant"
    private const val ACTIVITY = "app.mosaicos.assistant.voice.VoiceInputActivity"

    private val whisperAvailable by lazy {
        java.io.File("/product/etc/mosaic/models").listFiles { file ->
            file.isFile && file.name.startsWith("whisper") && file.name.endsWith(".bin")
        }?.any { it.canRead() && it.length() > 0 } == true
    }

    fun isAvailable(): Boolean = whisperAvailable

    fun intent(receiver: ResultReceiver): Intent = Intent()
        .setComponent(ComponentName(PACKAGE, ACTIVITY))
        .putExtra(EXTRA_RESULT_RECEIVER, receiver)
}
