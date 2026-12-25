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

import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFileGateway.Downloaded;
import com.lightningpom.asset.core.asset.AssetFileGateway.ExtractReport;
import com.lightningpom.asset.core.asset.AssetFileGateway.Listing;
import com.lightningpom.asset.core.asset.AssetFileGateway.TextFile;
import com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import com.lightningpom.asset.core.asset.AssetSessionInvalidator;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * {@link AssetFileGateway} over MINA's SFTP client, on top of the same authenticated connection the probe and
 * the terminal use.
 *
 * <p>This class is the facade: argument-to-operation routing, the constructors a deployment configures, and the
 * capacity numbers. The behaviour lives in the responsibility classes beside it - {@link SftpFileReader} and
 * {@link SftpFileWriter} for the single-entry operations, {@link SftpArchiveExtractor} and
 * {@link SftpArchiveCompressor} for the two archive operations, {@link SftpPaths} for the path rules,
 * {@link SftpFailures} for the error translation - so a change to one direction cannot renumber the other.
 *
 * <p>The host key and the credentials are decided by {@link MinaSshConnection} before any of those classes sees a
 * session, so a file request cannot be the one path that skips a pin. Connections are leased from
 * {@link SftpSessionPool}: the same asset and secret reuse one authenticated session for a short idle window
 * (P-4), a transport failure closes the connection instead of returning it, and the bean's {@link #close()}
 * closes whatever is idle. The pool key carries the pinned fingerprint, so a session accepted under one pin is
 * never handed to a request that expects another.
 *
 * <p>What the listing reports and what reads may do are intentionally different: a link is listed with its
 * target text, but reading through it is refused. The old product followed the link, which made the editor's
 * save write to a path the operator never saw; here the two facts cannot be confused.
 */
public final class MinaSftpFileGateway implements AssetFileGateway, AssetSessionInvalidator, AutoCloseable {

    /**
     * 10,000 rows in one directory listing. A page is built from the names and attributes of every entry, so an
     * unbounded directory turns one GET into an arbitrarily large response and an arbitrarily large sort; the
     * bound is the same order as the archive entry cap because it bounds the same shape - a small-file bomb
     * read back, not written. Refused rather than truncated: a listing that silently stopped at 10,000 rows
     * would look like a directory with 10,000 names, which is the one thing it must not say.
     */
    static final int MAX_ENTRIES = 10_000;

    private final SftpSessionPool sessions;
    private final SftpArchiveBudget archives;
    private final SftpFileReader reader;
    private final SftpFileWriter writer;
    private final SftpArchiveExtractor extractor;
    private final SftpArchiveCompressor compressor;

    /** The deployment's default: two archive operations and one gibibyte of staging. */
    public MinaSftpFileGateway() {
        this(AssetFileGateway.DEFAULT_MAX_CONCURRENT_ARCHIVES, AssetFileGateway.DEFAULT_STAGING_BYTES);
    }

    public MinaSftpFileGateway(int maxConcurrentArchives, long stagingCeiling) {
        this(maxConcurrentArchives, stagingCeiling, MAX_ENTRIES);
    }

    /**
     * The same gateway with a listing cap the caller chooses. The deployment's cap is {@link #MAX_ENTRIES}; this
     * constructor exists so the boundary can be tested against a real SFTP server without materializing ten
     * thousand files, and so a deployment that wants a smaller page has one place to say so.
     */
    MinaSftpFileGateway(int maxConcurrentArchives, long stagingCeiling, int maxEntries) {
        if (maxConcurrentArchives < 1) {
            throw new IllegalArgumentException("at least one archive operation has to be allowed");
        }
        if (stagingCeiling < AssetFileGateway.MAX_ARCHIVE_BYTES) {
            throw new IllegalArgumentException("the staging ceiling has to hold at least one archive ("
                    + AssetFileGateway.MAX_ARCHIVE_BYTES + " bytes)");
        }
        if (maxEntries < 1) {
            throw new IllegalArgumentException("a listing has to hold at least one entry");
        }
        this.sessions = new SftpSessionPool();
        this.archives = new SftpArchiveBudget(maxConcurrentArchives, stagingCeiling);
        this.reader = new SftpFileReader(sessions, maxEntries);
        this.writer = new SftpFileWriter(sessions);
        this.extractor = new SftpArchiveExtractor(sessions, archives);
        this.compressor = new SftpArchiveCompressor(sessions, archives);
    }

    @Override
    public Listing list(Asset asset, AssetCredentials credentials, String path) {
        return reader.list(asset, credentials, path);
    }

    @Override
    public TextFile readText(Asset asset, AssetCredentials credentials, String path) {
        return reader.readText(asset, credentials, path);
    }

    @Override
    public Downloaded download(Asset asset, AssetCredentials credentials, String path, Path destination) {
        return reader.download(asset, credentials, path, destination);
    }

    @Override
    public Written writeText(
            Asset asset, AssetCredentials credentials, String path, String content, String expectedSha256) {
        return writer.writeText(asset, credentials, path, content, expectedSha256);
    }

    @Override
    public Written upload(Asset asset, AssetCredentials credentials, String path, Path source, boolean replace) {
        return writer.upload(asset, credentials, path, source, replace);
    }

    @Override
    public void mkdir(Asset asset, AssetCredentials credentials, String path) {
        writer.mkdir(asset, credentials, path);
    }

    @Override
    public void rename(Asset asset, AssetCredentials credentials, String path, String newName) {
        writer.rename(asset, credentials, path, newName);
    }

    @Override
    public void chmod(Asset asset, AssetCredentials credentials, String path, int mode) {
        writer.chmod(asset, credentials, path, mode);
    }

    @Override
    public void delete(Asset asset, AssetCredentials credentials, String path, boolean recursive) {
        writer.delete(asset, credentials, path, recursive);
    }

    @Override
    public ExtractReport extract(
            Asset asset, AssetCredentials credentials, String archivePath, String targetPath, boolean replace) {
        return extractor.extract(asset, credentials, archivePath, targetPath, replace);
    }

    @Override
    public Written compress(
            Asset asset, AssetCredentials credentials, List<String> paths, String targetPath, boolean replace) {
        return compressor.compress(asset, credentials, paths, targetPath, replace);
    }

    /** Closes the idle SSH sessions the pool holds; in-flight leases close their own connection on release. */
    @Override
    public void close() {
        sessions.close();
    }

    /**
     * Drops this asset's idle sessions, whatever secret or pin they were pooled under. Called by a host-key
     * reset: a session accepted before the reset must never be handed to a request made after it.
     */
    @Override
    public void evict(UUID assetId) {
        sessions.evictAsset(assetId);
    }
}
