/**
 * The interface between the test harness and implementations of J73 (an interpreter, a bytecode
 * compiler). Implementations register themselves as {@link java.util.ServiceLoader} providers of
 * {@link org.j73.spi.J73Engine}; the harness runs every engine that offers a capability, so two
 * engines can be compared case by case.
 */
package org.j73.spi;
