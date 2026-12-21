package org.j73.spi;

import java.util.List;

/**
 * The result of {@link J73Engine#layout}: where the parts of a data object are allocated.
 *
 * @param bitSize BITSIZE of the object
 * @param words the number of words the object (for a table: an entry) occupies
 * @param items the allocation of the items, in declaration order
 * @param diagnostics the diagnostics
 */
public record LayoutResult(long bitSize, long words, List<Item> items, List<Diagnostic> diagnostics) {

    /**
     * The allocation of an item.
     *
     * @param name the name of the item
     * @param word the word within the entry, counted from 0
     * @param bit the starting bit within that word, counted from 0 at the left
     * @param bits the number of bits
     */
    public record Item(String name, long word, long bit, long bits) {}

    public LayoutResult {
        items = List.copyOf(items);
        diagnostics = List.copyOf(diagnostics);
    }
}
