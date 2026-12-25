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
package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.asset.core.asset.AssetFileAccessDeniedException;
import com.lightningpom.asset.core.asset.AssetFileConflictException;
import com.lightningpom.asset.core.asset.AssetFileNotFoundException;
import com.lightningpom.asset.core.asset.AssetUnreachableException;
import java.io.IOException;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;

/**
 * The adapter's one translation from an SFTP failure to the port's refusals.
 *
 * <p>A missing path, a refused permission and an existing name are answers about the file; everything else - a
 * dropped connection, a broken subsystem, a malformed reply - is the host being unreachable. The difference is
 * the operator's next step, so it is decided once here rather than at each call site.
 */
final class SftpFailures {

    private SftpFailures() {}

    static RuntimeException classify(String path, IOException failure) {
        if (failure instanceof SftpException sftp) {
            if (sftp.getStatus() == SftpConstants.SSH_FX_NO_SUCH_FILE
                    || sftp.getStatus() == SftpConstants.SSH_FX_NO_SUCH_PATH) {
                return new AssetFileNotFoundException("no such file or directory: " + path);
            }
            if (sftp.getStatus() == SftpConstants.SSH_FX_PERMISSION_DENIED) {
                return new AssetFileAccessDeniedException("the host refused " + path + " to this account");
            }
            if (sftp.getStatus() == SftpConstants.SSH_FX_FILE_ALREADY_EXISTS) {
                return new AssetFileConflictException(path + " already exists");
            }
        }
        return new AssetUnreachableException("cannot read " + path + " over SFTP", failure);
    }
}
