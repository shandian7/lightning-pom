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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The committed console bundle, under a ceiling and above a floor.
 *
 * <p>The slot under {@code next-access-gateway/src/main/resources/static/assets} is what ships inside the jar, so
 * its size is a delivery fact, not a build-hall artifact: a UI change that doubles the vendor chunk would be
 * visible here on every build, and the check is cheap because the files are committed. The perf item added it as
 * the ui half of its ratchet (D-1=A: a ratchet with a written headroom, not a per-PR byte budget).
 *
 * <p>The floor is the other half: a slot that shrank to nothing (a broken build, a deleted asset) would pass a
 * ceiling-only check. Both numbers are measured values with a margin, and raising the ceiling is a conscious
 * change that says why.
 */
class BundleSizeInventoryTest {

    /**
     * Measured 2026-11-21 (upgrade centre): 2,750,660 bytes of JavaScript, after ECharts entered through the
     * console's own chart wrapper. The previous ceiling (2,150,000, measured when the ratchet landed) predates charts: the
     * chart component is registered modularly - four chart families, the grid, tooltip, legend, data-zoom and
     * mark-line - and is still about seven hundred kilobytes. Raising the ceiling is the honest move rather
     * than dropping the charts the upgrade centre's progress face and the fleet dashboards are built on; the
     * number to watch is the shell chunk, which lazy-loads the chart chunk.
     *
     * <p>2,800,000 -> 2,850,000 on 2026-11-26: measured 2,813,634 after the pipeline console landed and
     * gained build/release/script deep links, stage snapshots and a script-run drawer. The screen is a lazy
     * chunk of its own; the growth is the page's own code, not a vendor change. Splitting ZRender from ECharts
     * leaves the largest chunk at 388,816 bytes, below the bundler's 500 KB warning threshold as well as this
     * ceiling.
     *
     * <p>2,850,000 -> 2,900,000 on 2026-11-28: measured 2,856,495 after phase-three 3B.2 added the
     * same-tenant chain editor and dispatch-event history. The growth is in the lazy Pipelines chunk
     * (84,444 bytes); vendor chunks and the 388,816-byte largest chunk are unchanged.
     *
     * <p>2,900,000 -> 3,000,000 on 2026-11-29: measured 2,917,247 after phase-three 3D added the graph
     * workbench (SVG editor, run graph, revision diff, import/export) and 3E.1 registered the three
     * cross-tenant grant error codes. The growth stays in the lazy Pipelines chunk; vendor chunks and
     * the 388,816-byte largest chunk are unchanged.
     *
     * <p>3,000,000 -> 3,050,000 on 2026-12-01: measured 3,015,448 after read failures moved beside the data
     * they belong to on every screen, and every mapped error code gained a label, next step and scope. The
     * growth is about 30 KB over 2,985,226, in the shell's guidance table and the lazy screen chunks; vendor
     * chunks and the 388,816-byte largest chunk are unchanged.
     *
     * <p>3,050,000 -> 3,100,000 on 2026-12-01: measured 3,053,452 after the UX walkthrough changes - grouped
     * navigation with a per-group icon and heavier head, a shared first-read list skeleton, the skip link,
     * and tokenised spacing/z-index/radius in the shell CSS. The growth sits in the shell chunk plus one new
     * lazy ListSkeleton chunk; vendor chunks and the 405,876-byte largest chunk are unchanged.
     *
     * <p>3,100,000 -> 3,200,000 on 2026-12-04: measured 3,121,914 after the operator pass - the home screen's
     * KPI strip and attention list, the pipeline console's run graph, revision panel and stage editors, and
     * the per-screen empty/failure states became their own modules, each a lazy chunk. The growth sits in
     * those screen chunks; the vendor chunks are unchanged and the largest chunk is still the antd-vendor
     * pair, at 425,197 bytes.
     *
     * <p>3,200,000 -> 3,250,000 on 2026-12-06: measured 3,209,210 after the UX anti-pattern batch - the entity
     * selectors and their per-domain wrappers became lazy chunks, the enum vocabulary joined both
     * catalogues, and the created-by/updated-by columns render through IdentifierText. The vendor chunks are
     * unchanged and the largest chunk is still the antd-vendor pair, at 428,443 bytes.
     *
     * <p>3,250,000 -> 3,350,000 on 2026-12-07: measured 3,281,240 after the lazy AI chat/model-settings screen
     * and its SSE client. The growth sits in AiScreen and shared API/i18n data; vendor chunks are unchanged
     * and the largest chunk remains the 428,443-byte antd-vendor pair.
     *
     * <p>3,350,000 -> 3,360,000 on 2026-12-10: measured 3,350,239 after the external MCP server screens
     * (the server list, the tool review drawer and the chat tool trace) and the refreshed API contract.
     * The growth sits in those screen chunks and the generated contract module; the vendor chunks are
     * unchanged and the largest chunk is still the antd-vendor pair, at 414,714 bytes.
     *
     * <p>3,380,000 -> 3,400,000 on 2026-12-16: measured 3,384,210 after the code-smell remediation split
     * (AiModels/Pipelines/PipelineGrants components, api/pipeline sub-domain modules and the refreshed
     * API contract). No dependency was added; the growth is module wiring in the lazy screen chunks and
     * the largest chunk remains 414,714 bytes.
     *
     * <p>3,400,000 -> 3,410,000 on 2026-12-17: measured 3,404,664 after splitting the remaining 20
     * oversized console components into hooks, columns and dialogs. No dependency was added; vendor chunks
     * and the 414,714-byte largest chunk are unchanged.
     */
    private static final long JS_CEILING = 3_410_000L;

    /**
     * Measured 26,567 bytes across three files on 2026-11-21. The earlier 12,000 ceiling was measured before
     * antd's cssinjs extraction grew with the console's component set (the theme, the chart data tables, the
     * upgrade cards); 20 KB of it is the single index file. CSS is a one-time download with the shell, so the
     * ceiling tracks growth rather than budget - the number to watch is the per-file split.
     *
     * <p>28,000 -> 30,000 on 2026-12-01: measured 29,312 after the inline failure stack, its tag/code/details
     * and action row joined the shared alert styles. The per-file split still carries the shell's index CSS;
     * no new CSS chunk was introduced.
     *
     * <p>30,000 -> 32,000 on 2026-12-01: measured 30,804 after the task-first home added the attention list
     * (44px rows, severity marks) and the KPI links' focus styles. It is still one shell CSS file, so the
     * one-time download grew by about 1.5 KB rather than gaining a chunk.
     *
     * <p>32,000 -> 33,000 on 2026-12-01: measured 32,166 after the UX walkthrough changes added the nav group
     * heads, skip link and compact-rail overlay styles to that same single shell CSS file; no new CSS chunk
     * appeared.
     *
     * <p>33,000 -> 34,000 on 2026-12-05: measured 33,766 after the apple-design review pass
     * (605c990) tightened contrast, focus-visible rings and severity marks across the console's screens. The
     * split is three files - the 27,935-byte index sheet, the 3,939-byte terminal panel sheet and the 1,892-byte
     * shell sheet - still one-time downloads with the shell rather than per-screen chunks.
     *
     * <p>34,000 -> 45,500 on 2026-12-06: measured 44,783 in total - the 38,952-byte index sheet plus the
     * 3,939-byte terminal panel and the 1,892-byte shell - after the gate rework landed: the split-screen
     * panel, the orbital backdrop layers, the tenant line and its indicator chips, the switcher's search
     * states and the self-serve door dimming all ride that same one-time download, and the hand-drawn
     * isometric scene added no asset of its own. Still three sheets; no new CSS chunk appeared.
     *
     * <p>45,500 -> 48,000 on 2026-12-07: measured 47,688 bytes after the lazy AI chat/model-settings screen
     * and its provider/model table joined the same one-time shell download. The split is still three sheets
     * (index, terminal panel, shell); no new CSS chunk appeared.
     *
     * <p>48,000 -> 50,000 on 2026-12-07: measured 48,815 bytes after the chat answer gained Markdown
     * headings, lists, blockquotes, tables and inline code. Still the same three sheets; the renderer itself
     * is JavaScript in the lazy AiScreen chunk, not a new CSS chunk.
     *
     * <p>50,000 -> 52,000 on 2026-12-10: measured 51,571 bytes after the external MCP server screens and the
     * chat tool trace added their own stylesheets - the server list, the tool review drawer and the tool
     * trace card. These are lazy screen chunks rather than the one-time shell download, so the shell split
     * did not change.
     *
     * <p>52,000 -> 52,600 on 2026-12-10: measured 52,421 bytes after the console navigation gained foldable
     * section heads (an accessible full-width press target with a chevron), hairline dividers that keep the
     * compact rail's sections legible, and the scroll-edge fades that say more screens wait above or below.
     *
     * <p>53,000 -> 53,300 on 2026-12-11: measured 53,234 bytes after the knowledge import dropzone's box metrics
     * left inline style objects for shared classes - the dashed target, its drag-active variant and the
     * file-row/submit gaps. The same move dropped the inline objects from the JavaScript, taking that total from
     * 3,372,494 down to 3,372,303.
     *
     * <p>53,300 -> 54,800 on 2026-12-13: measured 54,677 bytes after the Apple HIG accessibility pass added
     * larger press targets, visible focus rings, contrast fixes and motion-reduction rules across the console.
     * Still the same three sheets; no new CSS chunk appeared.
     *
     * <p>54,800 -> 58,000 on 2026-12-15: measured 57,284 bytes after the compact header admitted a
     * top-level `.lp-header--compact` single-row layout with fit tiers and the preferences drawer that
     * replaces the three inline Segmented groups below 768px of effective width, kept the header opaque,
     * gave the phone overview two adaptive KPI columns and tightened the desktop rail's item pitch. Still
     * the same three sheets; no new CSS chunk appeared.
     */
    private static final long CSS_CEILING = 58_000L;

    /** A real build is ~2 MB; a slot far below this is a truncated or half-committed build. */
    private static final long JS_FLOOR = 1_900_000L;

    /**
     * The per-chunk ceiling, the same number {@code ui/scripts/check-bundle-size.mjs} enforces as
     * {@code BUDGET_CHUNK_BYTES}. The two must agree: the script is the frontend gate and this is the
     * delivery-side witness, and a divergence would let a chunk grow past one of them.
     *
     * <p>The total ceiling above cannot see this. Measured 2026-12-02: the JS total was 2,764,730 bytes,
     * under {@link #JS_CEILING}, while {@code HomeCharts-DafnUoft.js} alone was 630,846 bytes - 16,446
     * over this ceiling. ECharts had entered through the console's own chart wrapper and landed in the
     * lazily loaded chart chunk, so the sum looked fine while the largest single transfer did not.
     */
    private static final long CHUNK_CEILING = 600 * 1024L;

    @Test
    void theCommittedBundleStaysUnderItsCeiling() {
        Path assets = repoRoot().resolve("next-access-gateway/src/main/resources/static/assets");
        List<Path> files;
        try (Stream<Path> walk = Files.walk(assets)) {
            files = walk.filter(Files::isRegularFile).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the committed bundle at " + assets, e);
        }
        long js = 0;
        long css = 0;
        int jsFiles = 0;
        Path largestChunk = null;
        long largestChunkBytes = 0;
        for (Path file : files) {
            String name = file.getFileName().toString();
            if (name.endsWith(".js")) {
                long bytes = size(file);
                js += bytes;
                jsFiles++;
                if (bytes > largestChunkBytes) {
                    largestChunkBytes = bytes;
                    largestChunk = file;
                }
            } else if (name.endsWith(".css")) {
                css += size(file);
            }
        }
        System.out.println("[bundle] jsFiles=" + jsFiles + " js=" + js + " css=" + css + " ceiling=" + JS_CEILING
                + " largestChunk="
                + (largestChunk == null ? "none" : largestChunk.getFileName() + "=" + largestChunkBytes)
                + " chunkCeiling=" + CHUNK_CEILING);
        assertTrue(
                js <= JS_CEILING,
                "the committed console bundle is " + js + " bytes of JavaScript, above the ceiling of " + JS_CEILING
                        + " (measured 2,038,959 when the ratchet landed). If the growth is intended, raise JS_CEILING in this test"
                        + " with the new measurement and say why in the ledger");
        assertTrue(
                js >= JS_FLOOR,
                "the committed bundle is " + js + " bytes, below the floor of " + JS_FLOOR
                        + " - the slot looks truncated rather than trimmed");
        assertTrue(css <= CSS_CEILING, "the committed CSS is " + css + " bytes, above the ceiling of " + CSS_CEILING);
        assertTrue(jsFiles >= 20, "only " + jsFiles + " chunk files were found, a real build emits more");
        assertTrue(
                largestChunkBytes <= CHUNK_CEILING,
                "the largest chunk is " + (largestChunk == null ? "none" : largestChunk.getFileName()) + " at "
                        + largestChunkBytes + " bytes, above the per-chunk ceiling of " + CHUNK_CEILING
                        + " (the JS total of " + js + " stays under " + JS_CEILING
                        + ", which is why the total alone misses it). Split the chunk or raise CHUNK_CEILING here"
                        + " and BUDGET_CHUNK_BYTES in ui/scripts/check-bundle-size.mjs together, with the new"
                        + " measurement and the reason in the ledger");
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot size " + file, e);
        }
    }

    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        Path parent = here.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("next-archtests"))) {
            return parent;
        }
        return here;
    }
}
