/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.session.transfer;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** Bitmap-derived missing-block and received-byte arithmetic for {@link PartialTransfer}. */
final class PartialTransferProgress {

    private PartialTransferProgress() {}

    static List<Integer> missingBlocks(BitSet received, int blockCount) {
        List<Integer> missing = new ArrayList<>();
        for (int index = 0; index < blockCount; index++) {
            if (!received.get(index)) {
                missing.add(index);
            }
        }
        return missing;
    }

    static int contiguousThrough(BitSet received) {
        int through = -1;
        while (received.get(through + 1)) {
            through++;
        }
        return through;
    }

    static long bytesReceived(BitSet received, int blockCount, long sizeBytes, int chunkBytes) {
        long bytes = 0;
        for (int index = 0; index < blockCount; index++) {
            if (received.get(index)) {
                bytes += index == blockCount - 1 ? sizeBytes - (long) index * chunkBytes : chunkBytes;
            }
        }
        return bytes;
    }
}
