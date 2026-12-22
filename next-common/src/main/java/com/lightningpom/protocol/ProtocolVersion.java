package com.lightningpom.protocol;

/**
 * Wire format version of the agent/control-plane contract. Major changes are breaking, minor
 * changes must stay readable by peers built against the previous minor.
 */
public record ProtocolVersion(int major, int minor) implements Comparable<ProtocolVersion> {

    /**
     * 2.0 removed the absolute-path dispatch frame. It was not a semantic change - V2 had already carried every
     * command - and that is why it could be a pure deletion: one frame shape, one way to name a directory.
     */
    public static final ProtocolVersion CURRENT = new ProtocolVersion(2, 0);

    /**
     * Same major means the frames are readable both ways; a peer on a newer minor is accepted, a
     * peer on an older major is refused outright rather than partially understood.
     */
    public boolean isCompatibleWith(ProtocolVersion peer) {
        return peer != null && peer.major == major;
    }

    @Override
    public int compareTo(ProtocolVersion other) {
        int byMajor = Integer.compare(major, other.major);
        return byMajor != 0 ? byMajor : Integer.compare(minor, other.minor);
    }
}
