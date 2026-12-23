package com.lightningpom.core.build;

import java.util.Locale;

/** The repository protocol a row names (M13b-1). The table keeps its historical name either way. */
public enum RepositoryKind {
    GIT,
    SVN;

    public static RepositoryKind parse(String text) {
        if (text == null || text.isBlank()) {
            return GIT;
        }
        return switch (text.trim().toUpperCase(Locale.ROOT)) {
            case "GIT" -> GIT;
            case "SVN" -> SVN;
            default -> throw new IllegalArgumentException("repository kind must be GIT or SVN");
        };
    }
}
