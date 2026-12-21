package org.j73.interp;

import org.j73.sema.Type;

/**
 * A field of storage that holds a value: its first bit, its width in bits, the type of the value
 * and the round-or-truncate attribute that applies when a fixed value is stored in it.
 */
record Place(long bit, long width, Type type, char rounding) {}
