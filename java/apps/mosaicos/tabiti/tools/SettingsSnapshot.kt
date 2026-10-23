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

internal class SettingsSnapshot<T> {
    private var content: ByteArray? = null
    private var value: T? = null

    // Only byte-identical content reuses the parsed value, because file timestamps can repeat within one tick.
    @Synchronized fun get(bytes: ByteArray, parse: (ByteArray) -> T): T {
        val previous = value
        if (previous != null && content?.contentEquals(bytes) == true) return previous
        return parse(bytes).also { content = bytes.copyOf(); value = it }
    }

    @Synchronized fun invalidate() { content = null; value = null }
}
