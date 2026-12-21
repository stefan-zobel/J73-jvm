package org.j73.sema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import org.j73.ast.Name;
import org.j73.testing.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Type equivalence, implicit conversion (1589C 7.0) and logical sizes (6.3.8). */
class TypeTest {

    private Types types;

    @BeforeEach
    void setUp() throws IOException {
        types = new Types(new Machine(TestData.profile("j73-32")));
    }

    private static Type.Int s(int n) {
        return new Type.Int(true, n);
    }

    private static Type.Int u(int n) {
        return new Type.Int(false, n);
    }

    private static Type.Status status(boolean defaultRep, List<String> names, List<Long> reps, int size) {
        return new Type.Status(new StatusList(names, reps, defaultRep), size);
    }

    private static Type.Pointer pointer(String type) {
        if (type == null) {
            return new Type.Pointer(null);
        }
        Symbol.TypeName t = new Symbol.TypeName(type, new Name(type, null), Symbol.TypeName.Kind.ITEM);
        return new Type.Pointer(new PointerTarget(t));
    }

    @Test
    void equivalence() {
        assertTrue(types.equivalent(s(15), s(15)));
        assertFalse(types.equivalent(s(15), u(15)));
        assertFalse(types.equivalent(s(15), s(14)));
        assertTrue(types.equivalent(new Type.Fixed(10, 5), new Type.Fixed(10, 5)));
        assertFalse(types.equivalent(new Type.Fixed(10, 5), new Type.Fixed(10, 6)));
        assertTrue(types.equivalent(new Type.Bit(3), new Type.Bit(3)));
        assertFalse(types.equivalent(new Type.Char(3), new Type.Char(4)));
        // default representations: the same constants in the same order and the same size
        Type.Status a = status(true, List.of("A", "B"), List.of(0L, 1L), 1);
        Type.Status b = status(true, List.of("A", "B"), List.of(0L, 1L), 1);
        Type.Status c = status(true, List.of("B", "A"), List.of(0L, 1L), 1);
        assertTrue(types.equivalent(a, b));
        assertFalse(types.equivalent(a, c));
        // specified representations: identical representations, order irrelevant
        Type.Status d = status(false, List.of("A", "B"), List.of(3L, 5L), 3);
        Type.Status e = status(false, List.of("B", "A"), List.of(5L, 3L), 3);
        assertTrue(types.equivalent(d, e));
        // typed pointers refer to the same type-declaration
        Type.Pointer p = pointer("TT");
        assertTrue(types.equivalent(p, new Type.Pointer(p.target())));
        assertFalse(types.equivalent(p, pointer("TT")));
        assertTrue(types.equivalent(pointer(null), pointer(null)));
    }

    @Test
    void implicitConversions() {
        assertTrue(types.implicitlyConvertible(s(31), u(5), false));
        assertTrue(types.implicitlyConvertible(new Type.Float(10), new Type.Float(20), false));
        assertFalse(types.implicitlyConvertible(new Type.Float(20), new Type.Float(10), false));
        assertTrue(types.implicitlyConvertible(new Type.Fixed(4, 4), new Type.Fixed(6, 5), false));
        assertFalse(types.implicitlyConvertible(new Type.Fixed(4, 4), new Type.Fixed(3, 8), false));
        assertTrue(types.implicitlyConvertible(new Type.Bit(8), new Type.Bit(3), false));
        assertFalse(types.implicitlyConvertible(new Type.Bit(8), new Type.Bit(1), true));
        assertTrue(types.implicitlyConvertible(new Type.Char(8), new Type.Char(3), false));
        assertTrue(types.implicitlyConvertible(pointer("TT"), pointer(null), false));
        assertFalse(types.implicitlyConvertible(pointer(null), pointer("TT"), false));
        assertTrue(types.implicitlyConvertible(Type.NULL, pointer("TT"), false));
        Type.Status a = status(true, List.of("A", "B"), List.of(0L, 1L), 1);
        Type.Status wider = status(true, List.of("A", "B"), List.of(0L, 1L), 4);
        assertTrue(types.implicitlyConvertible(a, wider, false));
        // no implicit conversions between type classes
        assertFalse(types.implicitlyConvertible(s(15), new Type.Float(24), false));
        assertFalse(types.implicitlyConvertible(new Type.Fixed(4, 4), new Type.Float(24), false));
        assertFalse(types.implicitlyConvertible(new Type.Float(24), s(15), false));
        assertFalse(types.implicitlyConvertible(new Type.Bit(8), new Type.Char(1), false));
    }

    @Test
    void logicalSizes() {
        assertEquals(16, types.bitSize(s(15)));
        assertEquals(15, types.bitSize(u(15)));
        assertEquals(16, types.bitSize(new Type.Fixed(10, 5)));
        assertEquals(7, types.bitSize(new Type.Bit(7)));
        assertEquals(24, types.bitSize(new Type.Char(3)));
        assertEquals(32, types.bitSize(new Type.Float(24)));
        assertEquals(32, types.bitSize(pointer(null)));
        assertEquals(2, types.bitSize(status(true, List.of("A", "B", "C"), List.of(0L, 1L, 2L), 2)));
        assertEquals(3, types.bitSize(status(false, List.of("A", "B"), List.of(-1L, 1L), 2)));
        // unpacked integers use the implemented size (IMPLINTSIZE)
        assertEquals(32, types.storageBits(s(5)));
        assertEquals(31, types.storageBits(u(5)));
    }

    @Test
    void integerResultTypes() {
        // S NN-1, NN the bits of a signed item with the larger size (5.1.1)
        assertEquals(s(31), types.integerResult(u(5), s(15)));
        assertEquals(s(63), types.integerResult(s(40), u(2)));
    }
}
