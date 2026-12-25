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
package com.lightningpom.core.enroll;

/**
 * The presented code is not one this control plane will act on: unknown, expired, or already spent.
 *
 * <p>Those three are deliberately one answer. A machine holding a code cannot tell whether it used it twice or
 * whether it was never valid, and telling it would turn this endpoint into a way to enumerate which codes have
 * been redeemed. The caller's own reason is logged, never returned.
 */
public class EnrollmentCodeRejectedException extends RuntimeException {

    public EnrollmentCodeRejectedException(String reason) {
        super(reason);
    }
}
