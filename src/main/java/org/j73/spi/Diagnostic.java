package org.j73.spi;

/**
 * A message about source text.
 *
 * @param severity how serious it is
 * @param unit the name of the unit
 * @param line the line, counted from 1; 0 if unknown
 * @param column the column, counted from 1; 0 if unknown
 * @param message the message
 */
public record Diagnostic(Severity severity, String unit, int line, int column, String message) {

    /** How serious a diagnostic is. */
    public enum Severity { ERROR, WARNING, NOTE }

    @Override
    public String toString() {
        if (unit.isEmpty() && line == 0) {
            // a diagnostic about the program as a whole has no place
            return severity.name().toLowerCase() + ": " + message;
        }
        return unit + ":" + line + ":" + column + ": " + severity.name().toLowerCase() + ": " + message;
    }
}
