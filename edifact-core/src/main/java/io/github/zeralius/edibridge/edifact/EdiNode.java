package io.github.zeralius.edibridge.edifact;

/**
 * A part of a message body: a segment, or a segment group that contains more of both. The tree
 * mirrors the message structure in the EDIFACT directory, e.g. a DESADV's SG10 (packing level)
 * holds SG11 (packages) and SG15 (lines).
 */
public sealed interface EdiNode permits Segment, SegmentGroup {}
