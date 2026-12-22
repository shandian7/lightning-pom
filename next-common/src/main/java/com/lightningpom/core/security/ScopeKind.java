package com.lightningpom.core.security;

/** How many rows of a resource type one role may see. ALL is deliberately absent. */
public enum ScopeKind {
    TENANT,
    SELF,
    CUSTOM
}
