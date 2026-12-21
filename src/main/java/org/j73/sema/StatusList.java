package org.j73.sema;

import java.util.List;

/**
 * The status list of a status type (1589C 2.1.1.6): the status constants in the order of their
 * representational values.
 *
 * @param constants the status constants (the text inside {@code V(...)}, in upper case), in list order
 * @param reps the representational value of each constant
 * @param defaultRepresentation whether the list contains only a default sublist
 */
public record StatusList(List<String> constants, List<Long> reps, boolean defaultRepresentation) {

    public StatusList {
        constants = List.copyOf(constants);
        reps = List.copyOf(reps);
    }

    /** The index of a constant in the list, or -1. */
    public int indexOf(String constant) {
        return constants.indexOf(constant);
    }

    public boolean contains(String constant) {
        return constants.contains(constant);
    }

    /** The representation of a constant. */
    public long rep(String constant) {
        return reps.get(constants.indexOf(constant));
    }

    /** The constant with the lowest representation. */
    public String first() {
        int best = 0;
        for (int i = 1; i < reps.size(); i++) {
            if (reps.get(i) < reps.get(best)) {
                best = i;
            }
        }
        return constants.get(best);
    }

    /** The constant with the highest representation. */
    public String last() {
        int best = 0;
        for (int i = 1; i < reps.size(); i++) {
            if (reps.get(i) > reps.get(best)) {
                best = i;
            }
        }
        return constants.get(best);
    }

    public long minRep() {
        return reps.stream().mapToLong(Long::longValue).min().orElse(0);
    }

    public long maxRep() {
        return reps.stream().mapToLong(Long::longValue).max().orElse(0);
    }

    /** Whether signed integer representation is used: the lowest representation is negative (2.1.1.6). */
    public boolean signed() {
        return minRep() < 0;
    }

    /**
     * The constant whose representation is {@code rep}, or null.
     */
    public String constantWithRep(long rep) {
        for (int i = 0; i < reps.size(); i++) {
            if (reps.get(i) == rep) {
                return constants.get(i);
            }
        }
        return null;
    }

    /**
     * The status equivalence of 7.0 apart from the size attribute: both default with the same
     * constants in the same order, or both specified with identical representations and the same
     * constants.
     */
    public boolean equivalent(StatusList other) {
        if (defaultRepresentation != other.defaultRepresentation || constants.size() != other.constants.size()) {
            return false;
        }
        if (defaultRepresentation) {
            return constants.equals(other.constants);
        }
        for (int i = 0; i < constants.size(); i++) {
            int j = other.constants.indexOf(constants.get(i));
            if (j < 0 || !other.reps.get(j).equals(reps.get(i))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < constants.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            if (!defaultRepresentation) {
                sb.append(reps.get(i)).append(' ');
            }
            sb.append("V(").append(constants.get(i)).append(')');
        }
        return sb.append(')').toString();
    }
}
