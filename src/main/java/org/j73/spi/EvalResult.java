package org.j73.spi;

import java.util.List;

/**
 * The result of {@link J73Engine#evaluate}.
 *
 * @param value the value in the notation of the documents: an integer or real literal, a bit
 *     literal such as {@code 1B'0101'}, a character literal, a status constant such as
 *     {@code V(RED)}, or {@code NULL}; null if the formula was rejected
 * @param type the type in J73 notation, such as {@code S 15}, {@code F 23}, {@code A 3,4},
 *     {@code B 8}, {@code C 5}; null if the formula was rejected
 * @param diagnostics the diagnostics
 */
public record EvalResult(String value, String type, List<Diagnostic> diagnostics) {

    public EvalResult {
        diagnostics = List.copyOf(diagnostics);
    }
}
