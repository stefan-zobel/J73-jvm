package org.j73.interp;

import org.j73.sema.Type;

/**
 * A field of storage that holds a value: its first bit, its width in bits, the type of the value
 * and the round-or-truncate attribute that applies when a fixed value is stored in it. {@code step}
 * is the distance between the words of the field, in words: 1, except for an entry of a parallel
 * table as a whole, whose words lie apart (2.1.2.2).
 */
record Place(long bit, long width, Type type, char rounding, long step) {
    Place(long bit, long width, Type type, char rounding) {
        this(bit, width, type, rounding, 1);
    }
}
