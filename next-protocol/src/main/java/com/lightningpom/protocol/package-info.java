/**
 * The wire contract between the control plane and an agent.
 *
 * <p>Codes in {@link com.lightningpom.protocol.MsgType} are append-only, and so is the shape of a body:
 * measured against {@code FrameCodec}, a receiver <em>ignores</em> a field it does not know but
 * <em>fails to construct</em> a record whose field is missing. Agents drift in version far more than
 * servers do, so the asymmetry decides the rule —
 *
 * <ul>
 *   <li>new optional data rides on a <strong>new message type with a new record</strong>, never on a new
 *       component of an existing one;
 *   <li>collections default to empty rather than exploding, because "the peer that sent this was written
 *       before the field existed" is a normal case, not a malformed frame;
 *   <li>a field that is genuinely required is validated in the constructor, so its absence is a rejection
 *       with a name, not a {@code NullPointerException} or a silent zero.
 * </ul>
 */
package com.lightningpom.protocol;
