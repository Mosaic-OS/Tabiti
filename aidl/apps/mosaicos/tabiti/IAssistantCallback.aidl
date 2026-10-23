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
package apps.mosaicos.tabiti;

import android.content.Intent;

/** Receives the result of a single {@code IAssistantService#ask} call. */
oneway interface IAssistantCallback {

    /** Streamed partial answer text, already stripped of tool-call markup. */
    void onToken(String text);

    /**
     * The finished answer.
     *
     * @param grounded  true when a tool produced the answer, false when it came from the
     *                  model weights alone and should be surfaced as possibly inaccurate
     * @param action    an optional intent built entirely by the engine from a fixed
     *                  allowlist, never from raw model output
     * @param autoRun   true when the action should be carried out immediately rather than
     *                  offered as a button
     * @param quiet     true when the effect already happened and is its own feedback, so
     *                  the UI should close rather than display anything
     */
    void onAnswer(String text, boolean grounded, in Intent action, String actionLabel,
            boolean autoRun, boolean quiet);

    void onError(int code, String message);

    /** Replaces the display-only preview, including clearing superseded tool narration. */
    void onPartialAnswer(String text);

    void onStateChanged(int state);
}
