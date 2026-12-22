package com.lightningpom.ai.core.kb;

/** A retrieved chunk and the score the mode that produced it assigned. */
public record KbHit(KbChunk chunk, double score) {}
