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

#pragma once

#include <sched.h>

#include <cstdint>

namespace mosaic {

// Workers spawned by ggml inherit the caller's mask, and a cpuset leaving fewer cores than threads would make
// ggml's spinning barrier oversubscribe them, so that case restores every allowed core.
inline void pinToCores(int64_t mask, int threads) {
    if (mask == 0 || threads <= 0) return;
    cpu_set_t wanted;
    CPU_ZERO(&wanted);
    for (int cpu = 0; cpu < 64; ++cpu) {
        if ((static_cast<uint64_t>(mask) >> cpu) & 1u) CPU_SET(cpu, &wanted);
    }
    cpu_set_t applied;
    CPU_ZERO(&applied);
    if (sched_setaffinity(0, sizeof(wanted), &wanted) == 0 &&
            sched_getaffinity(0, sizeof(applied), &applied) == 0 && CPU_COUNT(&applied) >= threads) {
        return;
    }
    cpu_set_t any;
    CPU_ZERO(&any);
    for (int cpu = 0; cpu < CPU_SETSIZE; ++cpu) CPU_SET(cpu, &any);
    sched_setaffinity(0, sizeof(any), &any);
}

}  // namespace mosaic
