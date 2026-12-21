package org.j73.testing;

import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.j73.spi.Engines;
import org.j73.spi.J73Engine;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;

/**
 * Runs the cases of a suite on every engine that has the needed capability.
 *
 * <p>Per engine, each case is a dynamic test. A case in the engine's pass list that fails fails
 * its test (a regression); a case not in the list that fails is reported as skipped with the
 * reason. Without any such engine the suite is a single skipped test.
 */
public final class EngineSuite {

    /** A case of a suite. */
    public interface Case {
        /** The id, as used in pass lists. */
        String id();

        /** The name shown by JUnit. */
        default String displayName() {
            return id();
        }
    }

    /**
     * Runs a case on an engine.
     *
     * @param <C> the type of the cases
     */
    @FunctionalInterface
    public interface Runner<C extends Case> {
        /** @return null if the case passes, otherwise why it fails */
        String run(J73Engine engine, C c) throws Exception;
    }

    private EngineSuite() {}

    /** Thrown by a runner when the engine cannot decide the case; the case is skipped and not counted. */
    public static final class NotApplicable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public NotApplicable(String message) {
            super(message);
        }
    }

    /**
     * The level at which to check a case. An engine that only parses checks at SYNTAX; then a
     * case that expects a rejection counts only if its flags contain {@code syntax}, which says
     * that the text breaks a syntax equation of the standard or a rule of its Section 8.
     *
     * @throws NotApplicable if the engine cannot decide the case
     */
    public static org.j73.spi.CheckLevel level(J73Engine engine, org.j73.spi.CheckLevel wanted, boolean expectReject,
            String flags) {
        if (engine.checkLevels().contains(wanted)) {
            return wanted;
        }
        if (expectReject && !List.of(flags.split(",")).contains("syntax")) {
            throw new NotApplicable("the case needs semantic checks; " + engine.name() + " checks syntax only");
        }
        return org.j73.spi.CheckLevel.SYNTAX;
    }

    /** The dynamic tests of a suite. */
    public static <C extends Case> Stream<DynamicNode> of(String suite, J73Engine.Capability capability,
            List<C> cases, Runner<C> runner) {
        List<J73Engine> engines = Engines.with(capability);
        if (engines.isEmpty()) {
            return Stream.of(DynamicTest.dynamicTest(suite + ": no engine with capability " + capability,
                    () -> abort("no engine registered (" + cases.size() + " cases waiting)")));
        }
        if (cases.isEmpty()) {
            return Stream.of(DynamicTest.dynamicTest(suite + ": no runnable cases",
                    () -> abort("no reviewed cases (use -Dj73.drafts=true for drafts)")));
        }
        List<DynamicNode> nodes = new ArrayList<>();
        for (J73Engine engine : engines) {
            PassList passList;
            try {
                passList = PassList.read(engine.name(), suite);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            List<DynamicNode> tests = new ArrayList<>();
            for (C c : cases) {
                tests.add(DynamicTest.dynamicTest(c.displayName(), () -> {
                    String failure;
                    try {
                        failure = runner.run(engine, c);
                    } catch (NotApplicable e) {
                        abort(e.getMessage());
                        return;
                    } catch (Exception | StackOverflowError e) {
                        failure = "exception: " + e;
                    }
                    if (failure == null) {
                        passList.record(c.id(), true);
                    } else {
                        passList.recordFailure(c.id(), failure);
                    }
                    if (failure != null) {
                        if (passList.listed(c.id())) {
                            fail("regression: " + failure);
                        }
                        abort(failure);
                    }
                }));
            }
            tests.add(DynamicTest.dynamicTest("summary", () -> System.out.println(passList.finish())));
            nodes.add(DynamicContainer.dynamicContainer(engine.name(), tests));
        }
        return nodes.stream();
    }
}
