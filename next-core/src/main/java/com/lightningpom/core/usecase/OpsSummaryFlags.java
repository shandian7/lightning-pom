package com.lightningpom.core.usecase;

import java.util.List;

/** Completeness flags of one tenant operations summary. */
public record OpsSummaryFlags(boolean complete, boolean judged, List<String> flags) {}
